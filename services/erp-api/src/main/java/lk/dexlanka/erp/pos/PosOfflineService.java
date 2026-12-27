package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.branches.BranchDirectory;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.serials.SerialFormat;
import lk.dexlanka.erp.waste.Markdowns;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * V123 (Phase A): the offline till. While online a till keeps an offline pack ({@link #pack}) and a block of offline
 * receipt numbers ({@link #reserve}); offline sales are imported in order when the network is back ({@link #receive})
 * and post exactly like an online completion: same pricing, tax, stock issue, ledger and drawer, with the offline
 * number and the device's time. A conflict never drops a sale:
 *
 * <ul>
 *   <li>a price changed since the pack: the sale posts at the price the till charged, flagged PRICE_CHANGED;
 *   <li>an item made inactive or taken off the till: posts, flagged ITEM_INACTIVE;
 *   <li>a unit code already sold elsewhere: another unit of the product in stock here is issued in its place, flagged
 *       UNIT_ALREADY_SOLD;
 *   <li>not enough free stock: what is free is issued and the rest flagged STOCK_SHORT (balances never go below
 *       zero);
 *   <li>its shift was counted before it arrived (SHIFT_CLOSED), or it cannot post as sold (a tax change, a closed
 *       period): the sale is HELD for a manager, who posts it ({@link #post}) or closes it with a note ({@link
 *       #resolve}). A held sale posted into its counted shift keeps that shift's business date, and its cash settles
 *       the over the count recorded (CASH_OVER_SHORT), so the counted drawer and the daily reconciliation still balance.
 * </ul>
 *
 * <p>Every flagged or held sale is listed in the Offline sync review ({@link #review}) until a manager resolves it.
 */
@Service
public class PosOfflineService {
    /** Offline receipt numbers reserved per block. */
    static final int BLOCK_SIZE = 200;
    /** How long a pack may be used offline after it was made. */
    static final Duration PACK_LIFE = Duration.ofHours(24);

    static final int MAX_ITEMS = 5000;
    static final int MAX_UNITS = 20000;

    private final Store s;
    private final PosAccess access;
    private final PosSaleService sales;
    private final ObjectMapper json;
    private final TransactionTemplate nested;
    private final Markdowns markdowns;
    private final BranchDirectory branches;

    PosOfflineService(
            Store s,
            PosAccess access,
            PosSaleService sales,
            ObjectMapper json,
            PlatformTransactionManager transactions,
            Markdowns markdowns,
            BranchDirectory branches) {
        this.s = s;
        this.markdowns = markdowns;
        this.branches = branches;
        this.access = access;
        this.sales = sales;
        this.json = json;
        this.nested = new TransactionTemplate(transactions);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    static String number(Map<String, Object> register, long offlineNo) {
        return register.get("receipt_prefix") + "-O-" + String.format("%06d", offlineNo);
    }

    // ------------------------------------------------------------------ pack and receipt blocks

    /**
     * What a till needs to sell offline on the register: its settings, the caller's own open shift, the cash and card
     * methods, every item and charge priced on the register on the shift's business date (barcodes, tax rate, unit
     * codes in stock), and this device's active block of offline numbers. {@code version} changes with the content;
     * {@code expires_at} is when the till stops selling offline on it.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> pack(Actor a, String registerId, String deviceId) {
        a.allow(PosAccess.TILL);
        require(deviceId != null && deviceId.matches(PosOfflineCommands.DEVICE), "A valid device id is required");
        var register = access.sellingRegister(a, registerId, false);
        var sessions = s.list("""
                SELECT x.id,x.number,x.business_date::text AS business_date,x.opened_at,x.opening_float
                FROM pos_sessions x WHERE x.tenant_id=? AND x.register_id=? AND x.status='OPEN' AND x.cashier_id=?""", a.tenant(), registerId, a.id());
        var out = packOf(a.tenant(), register, sessions.isEmpty() ? null : sessions.getFirst());
        out.put("cashier", Map.of("id", a.id(), "name", a.name()));
        out.put("block", activeBlock(a, registerId, deviceId, register));
        out.put("block_size", BLOCK_SIZE);
        return out;
    }

    /**
     * V126: the pack of a register for the shop server that serves it: the register's open shift whoever runs it (with
     * {@code cashier_id} and {@code cashier_name}; the shop server hands it only to that cashier), the same catalogue,
     * methods and unit codes. No cashier and no block: the shop server numbers from its own blocks.
     */
    Map<String, Object> shopPack(String tenant, Map<String, Object> register) {
        var sessions = s.list("""
                SELECT x.id,x.number,x.business_date::text AS business_date,x.opened_at,x.opening_float,
                       x.cashier_id,u.name AS cashier_name
                FROM pos_sessions x JOIN users u ON u.tenant_id=x.tenant_id AND u.id=x.cashier_id
                WHERE x.tenant_id=? AND x.register_id=? AND x.status='OPEN'""", tenant, register.get("id"));
        return packOf(tenant, register, sessions.isEmpty() ? null : sessions.getFirst());
    }

    /** The content of a pack (register, shift, methods, priced items, unit codes) with its version and lifetime. */
    private LinkedHashMap<String, Object> packOf(String t, Map<String, Object> register, Map<String, Object> session) {
        String registerId = str(register, "id");
        String warehouse = str(register, "warehouse_id");
        LocalDate date = session == null ? Store.today() : LocalDate.parse(str(session, "business_date"));

        var content = new LinkedHashMap<String, Object>();
        var reg = new LinkedHashMap<String, Object>();
        for (String k : List.of(
                "id",
                "code",
                "name",
                "warehouse_id",
                "warehouse_name",
                "receipt_prefix",
                "receipt_width",
                "receipt_language",
                "prices_include_tax",
                "max_discount_pct",
                "header_text",
                "footer_text")) reg.put(k, register.get(k));
        content.put("register", reg);
        // V132: the branch the till sells for (its receipt header and opening hours), null without one.
        content.put("branch", branches.brief(t, warehouse));
        content.put("session", session);
        content.put("business_date", date.toString());
        content.put(
                "methods",
                s.list(
                        "SELECT id,code,name,type,reference_required FROM pos_payment_methods WHERE tenant_id=? AND active AND type IN ('CASH','CARD') ORDER BY sort_order,code",
                        t));
        var items = s.list(
                """
                SELECT DISTINCT ON (e.kind,COALESCE(e.item_id,e.charge_code),COALESCE(e.unit,''))
                       e.kind,e.item_id,e.unit,e.charge_code,COALESCE(i.name,e.name) AS name,i.sku,e.price AS unit_price,
                       e.open_price,e.min_price,e.max_price,e.tax_code_id,t.code AS tax_code,
                       """ + PosCatalogInsights.SELLABLE + """
                         AS available,
                       i.type,CASE WHEN i.id IS NOT NULL THEN item_type_is_stocked(i.type) END AS stocked,
                       i.serial_tracked,i.serial_format,cat.name AS category
                FROM pos_price_entries e
                LEFT JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id
                LEFT JOIN tax_codes t ON t.tenant_id=e.tenant_id AND t.id=e.tax_code_id
                LEFT JOIN item_categories cat ON cat.tenant_id=i.tenant_id AND cat.id=i.category_id
                WHERE e.tenant_id=? AND e.active AND e.effective_from<=? AND (e.effective_to IS NULL OR e.effective_to>=?)
                  AND (e.register_id=? OR e.register_id IS NULL)
                  AND (e.branch_id IS NULL OR e.branch_id=branch_of_warehouse(e.tenant_id,?))
                  AND (i.id IS NULL OR (i.active AND i.sold_at_pos AND i.lifecycle_status<>'BLOCKED'))
                ORDER BY e.kind,COALESCE(e.item_id,e.charge_code),COALESCE(e.unit,''),(e.register_id IS NULL),
                         (e.branch_id IS NULL),e.effective_from DESC,e.created_at DESC,e.id
                LIMIT ?""",
                warehouse,
                date,
                warehouse,
                date,
                t,
                date,
                date,
                registerId,
                warehouse,
                MAX_ITEMS + 1);
        require(
                items.size() <= MAX_ITEMS,
                "This register prices more than " + MAX_ITEMS + " items: too many to sell offline");
        var ids = items.stream()
                .map(r -> (String) r.get("item_id"))
                .filter(x -> x != null)
                .distinct()
                .toArray(String[]::new);
        var barcodes = new HashMap<String, List<Map<String, Object>>>();
        if (ids.length > 0)
            for (var b : s.list("""
                    SELECT b.item_id,b.barcode,COALESCE(b.unit_code,i.uom) AS unit FROM item_barcodes b
                    JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id
                    WHERE b.tenant_id=? AND b.item_id = ANY(?) ORDER BY b.item_id,b.barcode""", t, new SqlArrayValue("text", (Object[]) ids))) {
                var code = new LinkedHashMap<String, Object>();
                code.put("barcode", b.get("barcode"));
                code.put("unit", b.get("unit"));
                barcodes.computeIfAbsent(str(b, "item_id"), k -> new ArrayList<>())
                        .add(code);
            }
        var rates = taxRates(t, date);
        for (var row : items) {
            row.put("tax_rate", row.get("tax_code_id") == null ? BigDecimal.ZERO : rates.get(str(row, "tax_code_id")));
            row.remove("tax_code_id");
            if (row.get("item_id") != null) {
                row.put("availability", PosQuery.availability(row));
                row.put("barcodes", barcodes.getOrDefault(str(row, "item_id"), List.of()));
            }
        }
        content.put("items", items);
        var units = s.list("""
                SELECT u.item_id,u.serial_no AS serial FROM serial_units u
                WHERE u.tenant_id=? AND u.warehouse_id=? AND u.status='IN_STOCK' ORDER BY u.item_id,u.serial_no LIMIT ?""", t, warehouse, MAX_UNITS);
        content.put("units", units);
        // V128: the markdown rules of the pack's items and the day-old units left, applied the same way offline.
        content.put("markdowns", markdowns.pack(t, warehouse, date, ids));
        String version = Store.sha256(s.encode(content)).substring(0, 16);
        var out = new LinkedHashMap<String, Object>();
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        out.put("version", version);
        out.put("generated_at", now.toString());
        out.put("expires_at", now.plus(PACK_LIFE).toString());
        out.putAll(content);
        return out;
    }

    /** The combined rate (percent) of each tax code on {@code date}: compound components apply to the tax before them. */
    private Map<String, BigDecimal> taxRates(String tenant, LocalDate date) {
        var out = new HashMap<String, BigDecimal>();
        var acc = new HashMap<String, BigDecimal>();
        for (var r : s.list("""
                SELECT c.id,c.kind,p.compound,
                       (SELECT v.rate FROM tax_rate_versions v WHERE v.tenant_id=p.tenant_id AND v.component_id=p.id
                          AND v.effective_from<=? ORDER BY v.effective_from DESC LIMIT 1) AS rate
                FROM tax_codes c LEFT JOIN tax_components p ON p.tenant_id=c.tenant_id AND p.tax_code_id=c.id
                WHERE c.tenant_id=? ORDER BY c.id,p.seq""", date, tenant)) {
            String code = str(r, "id");
            BigDecimal so = acc.getOrDefault(code, BigDecimal.ZERO);
            if ("STANDARD".equals(r.get("kind")) && r.get("rate") != null) {
                BigDecimal rate = dec(r.get("rate")).movePointLeft(2);
                BigDecimal tax = Boolean.TRUE.equals(r.get("compound")) ? rate.multiply(BigDecimal.ONE.add(so)) : rate;
                so = so.add(tax);
            }
            acc.put(code, so);
            out.put(code, so.movePointRight(2).setScale(4, RoundingMode.HALF_UP));
        }
        return out;
    }

    private Map<String, Object> activeBlock(Actor a, String registerId, String deviceId, Map<String, Object> register) {
        var rows = s.list("""
                SELECT id,first_no,last_no,last_used_no,reserved_at FROM pos_offline_blocks
                WHERE tenant_id=? AND register_id=? AND device_id=? AND reserved_by=? AND status='ACTIVE'
                ORDER BY first_no DESC LIMIT 1""", a.tenant(), registerId, deviceId, a.id());
        if (rows.isEmpty()) return null;
        var block = new LinkedHashMap<String, Object>(rows.getFirst());
        block.put("prefix", register.get("receipt_prefix") + "-O-");
        return block;
    }

    /**
     * Reserves the next {@value #BLOCK_SIZE} offline receipt numbers of the register for this device and user, and
     * retires the device's earlier block (its unused numbers stay unused: a gap the block explains). Numbers continue
     * after the register's last block, under the register's row lock, so blocks never overlap.
     */
    @Transactional
    public Map<String, Object> reserve(Actor a, PosOfflineCommands.Block c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-offline-block:" + c.registerId(), c, () -> {
            var register = access.sellingRegister(a, c.registerId(), true);
            s.db().update("""
                            UPDATE pos_offline_blocks SET status='RETIRED',retired_at=now()
                            WHERE tenant_id=? AND register_id=? AND device_id=? AND reserved_by=? AND status='ACTIVE'""", a.tenant(), c.registerId(), c.deviceId(), a.id());
            long first = s.db().queryForObject(
                            "SELECT COALESCE(MAX(last_no),0)+1 FROM pos_offline_blocks WHERE tenant_id=? AND register_id=?",
                            Long.class,
                            a.tenant(),
                            c.registerId());
            long last = first + BLOCK_SIZE - 1;
            String id = id();
            s.db().update(
                            "INSERT INTO pos_offline_blocks(id,tenant_id,register_id,device_id,reserved_by,first_no,last_no) VALUES(?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            c.registerId(),
                            c.deviceId(),
                            a.id(),
                            first,
                            last);
            s.audit(
                    a,
                    "POS_OFFLINE_BLOCK_RESERVED",
                    str(register, "code"),
                    "Offline receipts " + number(register, first) + " to " + number(register, last)
                            + " reserved for a till device",
                    "POS_REGISTER",
                    str(register, "id"));
            return activeBlock(a, c.registerId(), c.deviceId(), register);
        });
    }

    /**
     * V126: reserves the next {@code size} offline receipt numbers of the register for a shop server (device {@code
     * shop-<id>}, reserved by the administrator who created it) and retires its earlier block of the register. The shop
     * server hands parts of it to the tills that sell while the cloud is unreachable. Runs inside the shop server's
     * command ({@code a} is the shop server's actor).
     */
    Map<String, Object> reserveForShop(
            Actor a, String shopServerId, String reservedBy, Map<String, Object> register, int size) {
        String registerId = str(register, "id");
        String device = shopDevice(shopServerId);
        s.db().update("""
                        UPDATE pos_offline_blocks SET status='RETIRED',retired_at=now()
                        WHERE tenant_id=? AND register_id=? AND device_id=? AND status='ACTIVE'""", a.tenant(), registerId, device);
        long first = s.db().queryForObject(
                        "SELECT COALESCE(MAX(last_no),0)+1 FROM pos_offline_blocks WHERE tenant_id=? AND register_id=?",
                        Long.class,
                        a.tenant(),
                        registerId);
        long last = first + size - 1;
        String id = id();
        s.db().update(
                        "INSERT INTO pos_offline_blocks(id,tenant_id,register_id,device_id,reserved_by,first_no,last_no) VALUES(?,?,?,?,?,?,?)",
                        id,
                        a.tenant(),
                        registerId,
                        device,
                        reservedBy,
                        first,
                        last);
        s.db().update(
                        "INSERT INTO shop_server_blocks(id,tenant_id,shop_server_id,block_id,register_id) VALUES(?,?,?,?,?)",
                        id(),
                        a.tenant(),
                        shopServerId,
                        id,
                        registerId);
        s.audit(
                a,
                "POS_OFFLINE_BLOCK_RESERVED",
                str(register, "code"),
                "Offline receipts " + number(register, first) + " to " + number(register, last)
                        + " reserved for shop server " + a.name(),
                "POS_REGISTER",
                registerId);
        return shopBlock(a.tenant(), shopServerId, register);
    }

    /** The shop server's active block of the register, or null. */
    Map<String, Object> shopBlock(String tenant, String shopServerId, Map<String, Object> register) {
        var rows = s.list("""
                SELECT id,first_no,last_no,last_used_no,reserved_at FROM pos_offline_blocks
                WHERE tenant_id=? AND register_id=? AND device_id=? AND status='ACTIVE'
                ORDER BY first_no DESC LIMIT 1""", tenant, register.get("id"), shopDevice(shopServerId));
        if (rows.isEmpty()) return null;
        var block = new LinkedHashMap<String, Object>(rows.getFirst());
        block.put("prefix", register.get("receipt_prefix") + "-O-");
        return block;
    }

    static String shopDevice(String shopServerId) {
        return "shop-" + shopServerId;
    }

    /** The device's report while online: the last offline number it used and how many sales wait in its queue. */
    @Transactional
    public Map<String, Object> status(Actor a, PosOfflineCommands.Status c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-offline-status:" + c.blockId(), c, () -> {
            access.register(a, c.registerId(), false);
            var block = s.list(
                    "SELECT * FROM pos_offline_blocks WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), c.blockId());
            if (block.isEmpty()
                    || !c.registerId().equals(block.getFirst().get("register_id"))
                    || !c.deviceId().equals(block.getFirst().get("device_id"))
                    || !a.id().equals(block.getFirst().get("reserved_by")))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Offline receipt block not found");
            var b = block.getFirst();
            Long used = c.lastUsedNo();
            if (used != null)
                require(
                        used >= ((Number) b.get("first_no")).longValue()
                                && used <= ((Number) b.get("last_no")).longValue(),
                        "Offline number " + used + " is outside the device's block");
            s.db().update("""
                            UPDATE pos_offline_blocks SET queued=?,reported_at=now(),
                                   last_used_no=CASE WHEN ?::bigint IS NULL THEN last_used_no ELSE GREATEST(COALESCE(last_used_no,?::bigint),?::bigint) END
                            WHERE tenant_id=? AND id=?""", c.queued(), used, used, used, a.tenant(), c.blockId());
            return Map.of("queued", c.queued(), "reported", true);
        });
    }

    // ------------------------------------------------------------------ import

    /**
     * Imports one offline sale, idempotent per key (the till sends each queued sale with the key it was saved with). The
     * block, device and cashier must be the caller's own; the offline number is received once. The sale posts into
     * its shift when that shift is still open (an earlier business date too), else it is held for a manager; a sale
     * that cannot post as sold is held as well. 200 in every case, with {@code status} POSTED or HELD.
     */
    @Transactional
    public Map<String, Object> receive(Actor a, PosOfflineCommands.Sale c, String key) {
        return receive(a, c, key, null);
    }

    /**
     * V126: {@link #receive} of a sale a shop server forwards for the cashier {@code a} who took it, with the till's own
     * key: the sale may be numbered in the till's own block (device and cashier match, as from the till) or in a block
     * the cloud reserved for {@code shopServerId} (the shop server handed the till a part of it). Everything else is the
     * same import, so a sale sent by the till and again by the shop server is received once.
     */
    @Transactional
    Map<String, Object> receive(Actor a, PosOfflineCommands.Sale c, String key, String shopServerId) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-offline-sale:" + c.registerId(), c, () -> {
            var register = access.register(a, c.registerId(), true);
            var blocks = s.list("SELECT * FROM pos_offline_blocks WHERE tenant_id=? AND id=?", a.tenant(), c.blockId());
            boolean found =
                    !blocks.isEmpty() && c.registerId().equals(blocks.getFirst().get("register_id"));
            boolean own = found
                    && c.deviceId().equals(blocks.getFirst().get("device_id"))
                    && a.id().equals(blocks.getFirst().get("reserved_by"));
            boolean shops = found
                    && !own
                    && shopServerId != null
                    && !s.list(
                                    "SELECT 1 FROM shop_server_blocks WHERE tenant_id=? AND block_id=? AND shop_server_id=?",
                                    a.tenant(),
                                    c.blockId(),
                                    shopServerId)
                            .isEmpty();
            if (!own && !shops)
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Offline receipt block not found");
            var block = blocks.getFirst();
            long first = ((Number) block.get("first_no")).longValue();
            long last = ((Number) block.get("last_no")).longValue();
            require(
                    c.offlineNo() >= first && c.offlineNo() <= last,
                    "Offline receipt " + c.number() + " is outside its block (" + number(register, first) + " to "
                            + number(register, last) + ")");
            require(
                    c.number().equals(number(register, c.offlineNo())),
                    "Offline receipt " + c.number() + " should be numbered " + number(register, c.offlineNo()));
            if (!s.list(
                            "SELECT 1 FROM pos_offline_sales WHERE tenant_id=? AND register_id=? AND offline_no=?",
                            a.tenant(),
                            c.registerId(),
                            c.offlineNo())
                    .isEmpty()) {
                var problem = ProblemDetail.forStatusAndDetail(
                        HttpStatus.CONFLICT, "Offline receipt " + c.number() + " was already received");
                problem.setProperty("code", "OFFLINE_NUMBER_USED");
                throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
            }
            var sessions = s.list(
                    "SELECT * FROM pos_sessions WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), c.sessionId());
            if (sessions.isEmpty() || !c.registerId().equals(sessions.getFirst().get("register_id")))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found");
            var session = sessions.getFirst();
            require(
                    a.id().equals(session.get("cashier_id")),
                    "Offline sales sync into the cashier's own shift: sign in as the cashier who took them");
            var conflicts = new ArrayList<Map<String, Object>>();
            OffsetDateTime soldAt = OffsetDateTime.parse(c.soldAt());
            OffsetDateTime opened = time(session.get("opened_at"));
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            if (soldAt.isBefore(opened.minusMinutes(15)) || soldAt.isAfter(now.plusMinutes(15)))
                conflicts.add(PosSaleService.conflict(
                        "DEVICE_CLOCK", "The till's clock said " + soldAt + "; the receipt is timed inside its shift"));
            OffsetDateTime completedAt = soldAt.isBefore(opened) ? opened : soldAt.isAfter(now) ? now : soldAt;
            boolean open = "OPEN".equals(session.get("status"));
            if (!Boolean.TRUE.equals(register.get("active")))
                conflicts.add(PosSaleService.conflict(
                        "REGISTER_INACTIVE", "Register " + register.get("code") + " was made inactive"));
            String saleId = null;
            if (!open)
                conflicts.add(PosSaleService.conflict(
                        "SHIFT_CLOSED",
                        "Shift " + session.get("number")
                                + " was counted before this sale arrived: a manager posts it"));
            else saleId = post(a, register, session, c, soldAt, completedAt, a.id(), false, conflicts);
            String id = id();
            String status = saleId == null ? "HELD" : "POSTED";
            String review = saleId != null && conflicts.isEmpty() ? "NONE" : "OPEN";
            s.db().update(
                            """
                            INSERT INTO pos_offline_sales(id,tenant_id,register_id,block_id,session_id,offline_no,number,device_id,
                                cashier_id,sold_at,business_date,pack_version,total_amount,payload,status,sale_id,conflicts,
                                review_status,received_by,posted_at,posted_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?::jsonb,?,?,?,?)""",
                            id,
                            a.tenant(),
                            c.registerId(),
                            c.blockId(),
                            c.sessionId(),
                            c.offlineNo(),
                            c.number(),
                            c.deviceId(),
                            a.id(),
                            soldAt,
                            LocalDate.parse(String.valueOf(session.get("business_date"))),
                            c.packVersion(),
                            c.expectedTotal(),
                            s.encode(c),
                            status,
                            saleId,
                            s.encode(conflicts),
                            review,
                            a.id(),
                            saleId == null ? null : Timestamp.from(now.toInstant()),
                            saleId == null ? null : a.id());
            s.db().update(
                            "UPDATE pos_offline_blocks SET last_used_no=GREATEST(COALESCE(last_used_no,?),?) WHERE tenant_id=? AND id=?",
                            c.offlineNo(),
                            c.offlineNo(),
                            a.tenant(),
                            c.blockId());
            if (saleId == null)
                s.audit(
                        a,
                        "POS_OFFLINE_SALE_HELD",
                        c.number(),
                        "Offline sale held for a manager: " + codes(conflicts),
                        "POS_OFFLINE_SALE",
                        id);
            else if (!conflicts.isEmpty())
                s.audit(
                        a,
                        "POS_OFFLINE_SALE_FLAGGED",
                        c.number(),
                        "Offline sale posted, flagged for review: " + codes(conflicts),
                        "POS_OFFLINE_SALE",
                        id);
            return result(a, id);
        });
    }

    /**
     * Posts the sale in a nested transaction (a savepoint): the cart's unit codes are checked first (a unit sold
     * elsewhere is replaced by another unit in stock here), then {@code PosSaleService.sellOffline}. When posting
     * fails, everything it wrote is rolled back to the savepoint and the reason is added to {@code conflicts}; null is
     * returned and the caller holds the sale.
     */
    private String post(
            Actor a,
            Map<String, Object> register,
            Map<String, Object> session,
            PosOfflineCommands.Sale c,
            OffsetDateTime soldAt,
            OffsetDateTime completedAt,
            String cashierId,
            boolean afterClose,
            List<Map<String, Object>> conflicts) {
        LocalDate date = LocalDate.parse(String.valueOf(session.get("business_date")));
        var found = new ArrayList<Map<String, Object>>();
        var cart = substituteUnits(a, register, c.cart(), date, found);
        var offline = new PosSaleService.Offline(
                c.offlineNo(), c.number(), soldAt, completedAt, cashierId, c.packPrices(), afterClose, found);
        try {
            var receipt = nested.execute(
                    tx -> sales.sellOffline(a, session, register, cart, c.tenders(), c.expectedTotal(), offline));
            conflicts.addAll(found);
            @SuppressWarnings("unchecked")
            var sale = (Map<String, Object>) receipt.get("sale");
            return str(sale, "id");
        } catch (ErrorResponseException | DataAccessException e) {
            conflicts.addAll(found);
            conflicts.add(PosSaleService.conflict("NOT_POSTED", reason(e)));
            return null;
        }
    }

    private static String reason(RuntimeException e) {
        String text;
        if (e instanceof ResponseStatusException r) text = r.getReason();
        else if (e instanceof ErrorResponseException r) text = r.getBody().getDetail();
        else {
            var cause = ((DataAccessException) e).getMostSpecificCause();
            text = cause.getMessage();
        }
        if (text == null || text.isBlank()) text = "The sale could not be posted";
        text = text.strip().replaceAll("\\s+", " ");
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    /**
     * The cart with every unit code that cannot be sold here any more (sold on another till, moved) replaced by another
     * unit of the same product in stock here, each replacement flagged. A code with no replacement stays, so posting
     * fails and the sale is held.
     */
    private PosCommands.Cart substituteUnits(
            Actor a,
            Map<String, Object> register,
            PosCommands.Cart cart,
            LocalDate date,
            List<Map<String, Object>> found) {
        String warehouse = str(register, "warehouse_id");
        var taken = new HashSet<String>();
        for (var l : cart.lines())
            if (l.serials() != null) for (var code : l.serials()) taken.add(SerialFormat.normalize(code));
        var lines = new ArrayList<PosCommands.Line>();
        boolean changed = false;
        for (var l : cart.lines()) {
            if (l.itemId() == null || l.serials() == null || l.serials().isEmpty()) {
                lines.add(l);
                continue;
            }
            var serials = new ArrayList<String>();
            for (var code : l.serials()) {
                String serial = SerialFormat.normalize(code);
                var units = s.list(
                        "SELECT status,warehouse_id FROM serial_units WHERE tenant_id=? AND item_id=? AND serial_no=?",
                        a.tenant(),
                        l.itemId(),
                        serial);
                var unit = units.isEmpty() ? null : units.getFirst();
                if (unit != null
                        && "IN_STOCK".equals(unit.get("status"))
                        && warehouse.equals(unit.get("warehouse_id"))) {
                    serials.add(code);
                    continue;
                }
                String why = unit == null
                        ? " is not registered"
                        : "SOLD".equals(unit.get("status"))
                                ? " was already sold"
                                : !"IN_STOCK".equals(unit.get("status"))
                                        ? " is " + SerialFormatLabels.status(unit.get("status"))
                                        : " is at another location";
                var others = s.list(
                        """
                        SELECT u.serial_no FROM serial_units u
                        JOIN lots l ON l.tenant_id=u.tenant_id AND in_company(l.company_id) AND l.id=u.lot_id
                        WHERE u.tenant_id=? AND u.item_id=? AND u.warehouse_id=? AND u.status='IN_STOCK'
                          AND l.status NOT IN ('QUARANTINE','REJECTED') AND (l.expiry_date IS NULL OR l.expiry_date>=?)
                          AND NOT (u.serial_no = ANY(?))
                        ORDER BY u.serial_no LIMIT 1""", a.tenant(), l.itemId(), warehouse, date, new SqlArrayValue("text", taken.toArray()));
                var conflict = PosSaleService.conflict("UNIT_ALREADY_SOLD", "");
                conflict.put("item_id", l.itemId());
                conflict.put("serial", serial);
                if (others.isEmpty()) {
                    conflict.put(
                            "detail", "Code " + serial + why + " and no other unit of the product is in stock here");
                    serials.add(code);
                } else {
                    String other = str(others.getFirst(), "serial_no");
                    taken.add(other);
                    conflict.put("substitute", other);
                    conflict.put(
                            "detail",
                            "Code " + serial + why + " when this sale arrived; unit " + other
                                    + " was issued in its place. Check which unit left the shop");
                    serials.add(other);
                    changed = true;
                }
                found.add(conflict);
            }
            lines.add(new PosCommands.Line(
                    l.itemId(),
                    l.chargeCode(),
                    l.unit(),
                    l.quantity(),
                    l.unitPrice(),
                    l.discountPct(),
                    l.discountAmount(),
                    serials));
        }
        return changed
                ? new PosCommands.Cart(
                        cart.customerId(), lines, cart.saleDiscountPct(), cart.saleDiscountAmount(), cart.overrideIds())
                : cart;
    }

    /** Unit status words for a conflict ({@code SerialQuery.statusLabel} is package-private to serials). */
    private static final class SerialFormatLabels {
        static String status(Object status) {
            return switch (String.valueOf(status)) {
                case "RETURNED" -> "returned and waiting to be checked";
                case "RESERVED" -> "reserved for a stock transfer";
                case "DEFECTIVE" -> "marked defective";
                case "SCRAPPED" -> "scrapped";
                default -> String.valueOf(status).toLowerCase();
            };
        }
    }

    private static OffsetDateTime time(Object value) {
        if (value instanceof OffsetDateTime o) return o;
        if (value instanceof Timestamp ts) return ts.toInstant().atOffset(ZoneOffset.UTC);
        if (value instanceof java.time.Instant i) return i.atOffset(ZoneOffset.UTC);
        return OffsetDateTime.parse(String.valueOf(value).replace(' ', 'T'));
    }

    private static String codes(List<Map<String, Object>> conflicts) {
        var out = new ArrayList<String>();
        for (var c : conflicts) if (!out.contains(str(c, "code"))) out.add(str(c, "code"));
        return String.join(", ", out);
    }

    // ------------------------------------------------------------------ review

    private Map<String, Object> result(Actor a, String id) {
        var row = s.one("""
                SELECT o.id,o.number,o.status,o.review_status,o.sale_id,o.conflicts,o.business_date::text AS business_date,
                       o.total_amount,p.number AS sale_number
                FROM pos_offline_sales o LEFT JOIN pos_sales p ON p.tenant_id=o.tenant_id AND p.id=o.sale_id
                WHERE o.tenant_id=? AND o.id=?""", a.tenant(), id);
        return withConflicts(row);
    }

    private Map<String, Object> withConflicts(Map<String, Object> row) {
        var out = new LinkedHashMap<String, Object>(row);
        try {
            out.put("conflicts", json.readValue(String.valueOf(row.get("conflicts")), List.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read the conflicts of offline sale " + row.get("number"), e);
        }
        return out;
    }

    /**
     * The Offline sync review: offline sales with an open review (or all, newest first), and per register the
     * devices' blocks: numbers used, sales received, still waiting to sync as last reported.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> review(Actor a, String status, String registerId, int limit) {
        a.allow(PosAccess.BACK_OFFICE);
        require(limit >= 1 && limit <= 500, "limit must be between 1 and 500");
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        String where = "";
        if (!"all".equalsIgnoreCase(status)) where += " AND o.review_status='OPEN'";
        if (registerId != null && !registerId.isBlank()) {
            where += " AND o.register_id=?";
            args.add(registerId);
        }
        args.add(limit);
        var items = new ArrayList<Map<String, Object>>();
        for (var r : s.list("""
                SELECT o.id,o.number,o.status,o.review_status,o.sold_at,o.received_at,o.business_date::text AS business_date,
                       o.total_amount,o.conflicts,o.sale_id,p.number AS sale_number,o.resolution_note,o.resolved_at,
                       rv.name AS resolved_by_name,r.code AS register_code,r.name AS register_name,x.number AS session_number,
                       x.status AS session_status,u.name AS cashier
                FROM pos_offline_sales o JOIN pos_registers r ON r.tenant_id=o.tenant_id AND r.id=o.register_id
                JOIN pos_sessions x ON x.tenant_id=o.tenant_id AND x.id=o.session_id
                JOIN users u ON u.tenant_id=o.tenant_id AND u.id=o.cashier_id
                LEFT JOIN users rv ON rv.tenant_id=o.tenant_id AND rv.id=o.resolved_by
                LEFT JOIN pos_sales p ON p.tenant_id=o.tenant_id AND p.id=o.sale_id
                WHERE o.tenant_id=?""" + where + " ORDER BY o.received_at DESC,o.id DESC LIMIT ?", args.toArray()))
            items.add(withConflicts(r));
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put(
                "open",
                s.db().queryForObject(
                                "SELECT COUNT(*) FROM pos_offline_sales WHERE tenant_id=? AND review_status='OPEN'",
                                Long.class,
                                a.tenant()));
        out.put("blocks", s.list("""
                SELECT r.code AS register_code,b.id,b.first_no,b.last_no,b.status,b.last_used_no,b.queued,b.reported_at,
                       b.reserved_at,u.name AS reserved_by_name,
                       (SELECT COUNT(*) FROM pos_offline_sales o WHERE o.tenant_id=b.tenant_id AND o.block_id=b.id) AS received,
                       r.receipt_prefix || '-O-' AS prefix
                FROM pos_offline_blocks b JOIN pos_registers r ON r.tenant_id=b.tenant_id AND r.id=b.register_id
                JOIN users u ON u.tenant_id=b.tenant_id AND u.id=b.reserved_by
                WHERE b.tenant_id=? AND (b.status='ACTIVE' OR b.reserved_at > now() - interval '7 days')
                ORDER BY r.code,b.first_no DESC LIMIT 100""", a.tenant()));
        return out;
    }

    private Map<String, Object> lockForReview(Actor a, String id) {
        var probe = s.list("SELECT register_id FROM pos_offline_sales WHERE tenant_id=? AND id=?", a.tenant(), id);
        if (probe.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Offline sale not found");
        access.register(a, str(probe.getFirst(), "register_id"), true);
        var row = s.one("SELECT * FROM pos_offline_sales WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
        require(
                "OPEN".equals(row.get("review_status")),
                "The review of offline sale " + row.get("number") + " is closed");
        return row;
    }

    /**
     * A manager posts a held offline sale into its own shift: while the shift is open as an ordinary offline sale, once
     * it is counted on the shift's business date with its cash settling the counted over. The sale stays held (409)
     * when it still cannot post.
     */
    @Transactional
    public Map<String, Object> post(Actor a, String id, PosOfflineCommands.Post c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-offline-post:" + id, c, () -> {
            var row = lockForReview(a, id);
            require("HELD".equals(row.get("status")), "Offline sale " + row.get("number") + " is already posted");
            var register = access.register(a, str(row, "register_id"), false);
            var session = s.one(
                    "SELECT * FROM pos_sessions WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    row.get("session_id"));
            PosOfflineCommands.Sale sale;
            try {
                sale = json.readValue(String.valueOf(row.get("payload")), PosOfflineCommands.Sale.class);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Could not read offline sale " + row.get("number"), e);
            }
            boolean afterClose = !"OPEN".equals(session.get("status"));
            OffsetDateTime soldAt = time(row.get("sold_at"));
            OffsetDateTime opened = time(session.get("opened_at"));
            OffsetDateTime end = afterClose && session.get("counted_at") != null
                    ? time(session.get("counted_at"))
                    : OffsetDateTime.now(ZoneOffset.UTC);
            OffsetDateTime completedAt = soldAt.isBefore(opened) ? opened : soldAt.isAfter(end) ? end : soldAt;
            var conflicts = new ArrayList<Map<String, Object>>();
            String saleId = post(
                    a, register, session, sale, soldAt, completedAt, str(row, "cashier_id"), afterClose, conflicts);
            if (saleId == null) {
                var failure = conflicts.stream()
                        .filter(x -> "NOT_POSTED".equals(x.get("code")))
                        .map(x -> str(x, "detail"))
                        .findFirst()
                        .orElse("The sale could not be posted");
                throw new ResponseStatusException(HttpStatus.CONFLICT, failure);
            }
            var all = new ArrayList<Map<String, Object>>();
            try {
                all.addAll(json.readValue(String.valueOf(row.get("conflicts")), List.class));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
            all.addAll(conflicts);
            s.db().update("""
                            UPDATE pos_offline_sales SET status='POSTED',sale_id=?,posted_at=now(),posted_by=?,conflicts=?::jsonb
                            WHERE tenant_id=? AND id=?""", saleId, a.id(), s.encode(all), a.tenant(), id);
            s.audit(
                    a,
                    "POS_OFFLINE_SALE_POSTED",
                    str(row, "number"),
                    "Held offline sale posted into shift " + session.get("number")
                            + (afterClose ? " after its count (cash settles the counted over)" : "")
                            + (c.note() == null || c.note().isBlank()
                                    ? ""
                                    : " · " + c.note().strip()),
                    "POS_OFFLINE_SALE",
                    id);
            return result(a, id);
        });
    }

    /** A manager closes the review of an offline sale; a held sale closed without posting needs a note (why). */
    @Transactional
    public Map<String, Object> resolve(Actor a, String id, PosOfflineCommands.Resolve c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-offline-resolve:" + id, c, () -> {
            var row = lockForReview(a, id);
            String note =
                    c.note() == null || c.note().isBlank() ? null : c.note().strip();
            boolean held = "HELD".equals(row.get("status"));
            require(
                    !held || note != null,
                    "Say why offline sale " + row.get("number") + " is closed without posting (a duplicate, say)");
            s.db().update("""
                            UPDATE pos_offline_sales SET review_status='RESOLVED',resolved_at=now(),resolved_by=?,resolution_note=?
                            WHERE tenant_id=? AND id=?""", a.id(), note, a.tenant(), id);
            s.audit(
                    a,
                    "POS_OFFLINE_REVIEW_RESOLVED",
                    str(row, "number"),
                    (held ? "Offline sale closed without posting" : "Offline sale reviewed")
                            + (note == null ? "" : " · " + note),
                    "POS_OFFLINE_SALE",
                    id);
            return result(a, id);
        });
    }
}
