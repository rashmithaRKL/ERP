package lk.dexlanka.erp.banking;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the bank reconciliation commands ({@code /api/banking/**}, V80; FINANCE and ADMIN).
 *
 * <p>Component names are the JSON field names and, serialized in declaration order, the idempotency payload hash: never
 * rename or reorder them; add optional components at the end.
 */
public final class BankingCommands {
    public static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    /** The date formats a statement column may use (Java patterns; parsed strictly, month names in English). */
    public static final String DATE_FORMATS =
            "yyyy-MM-dd|dd/MM/yyyy|MM/dd/yyyy|d/M/yyyy|M/d/yyyy|dd-MM-yyyy|dd\\.MM\\.yyyy|yyyy/MM/dd|dd MMM yyyy|dd-MMM-yyyy";

    /** Most rows in one statement import. */
    public static final int MAX_ROWS = 5000;

    private BankingCommands() {}

    /**
     * Registers a ledger account for reconciliation. {@code accountNumber} may be the full bank account number: only its
     * last four digits are stored. The opening reconciled balance is the balance bank and books agreed on {@code
     * openingDate}; nothing on or before that date is reconciled here.
     */
    public record Account(
            @NotBlank @Size(max = 80) String glAccountId,
            @NotBlank @Size(max = 120) String bankName,
            @NotBlank @Pattern(regexp = "[0-9 -]{4,40}") String accountNumber,
            @NotBlank @Pattern(regexp = DATE) String openingDate,

            @NotNull @Digits(integer = 12, fraction = 2) BigDecimal openingBalance) {}

    /** Edits a bank account. A null {@code accountNumber} keeps the stored last four digits. */
    public record AccountUpdate(
            @NotBlank @Size(max = 120) String bankName,
            @Pattern(regexp = "[0-9 -]{4,40}") String accountNumber,
            @NotBlank @Pattern(regexp = DATE) String openingDate,
            @NotNull @Digits(integer = 12, fraction = 2) BigDecimal openingBalance,
            @NotNull Boolean active) {}

    /**
     * How the columns of a statement file map to statement lines (0-based column numbers). {@code skipRows} header rows
     * are ignored. {@code amountMode} SIGNED reads one amount column (negative = money out; {@code (1.00)}, a trailing
     * minus and DR/CR suffixes are understood); DEBIT_CREDIT reads a debit (money out) and a credit (money in) column.
     * {@code decimalSeparator} is "." or ","; the other one is read as a thousands separator.
     */
    public record Mapping(
            @NotNull @Min(0) @Max(50) Integer skipRows,
            @NotBlank @Pattern(regexp = DATE_FORMATS) String dateFormat,
            @NotNull @Min(0) @Max(49) Integer dateColumn,
            @Min(0) @Max(49) Integer descriptionColumn,
            @Min(0) @Max(49) Integer referenceColumn,

            @NotBlank @Pattern(regexp = "SIGNED|DEBIT_CREDIT")
            String amountMode,

            @Min(0) @Max(49) Integer amountColumn,
            @Min(0) @Max(49) Integer debitColumn,
            @Min(0) @Max(49) Integer creditColumn,
            @Min(0) @Max(49) Integer balanceColumn,
            @NotBlank @Pattern(regexp = "[.,]") String decimalSeparator) {}

    /**
     * A statement import (and its read-only preview): the raw rows of the CSV the browser read, the mapping, and the
     * optional opening and closing balances printed on the statement. {@code saveTemplate} stores the mapping on the
     * bank account for the next import.
     */
    public record Import(
            @Size(max = 200) String fileName,
            @NotNull @Valid Mapping mapping,
            @NotNull @Size(min = 1, max = MAX_ROWS) List<@NotNull @Size(max = 50) List<@Size(max = 500) String>> rows,
            @Digits(integer = 12, fraction = 2) BigDecimal openingBalance,
            @Digits(integer = 12, fraction = 2) BigDecimal closingBalance,
            Boolean saveTemplate) {}

    /**
     * One match: statement lines and ledger (cash-book) lines whose amounts add up exactly; one side has exactly one line.
     * {@code kind} SUGGESTED confirms an auto-match suggestion ({@code rule} and {@code score} are kept for the audit).
     */
    public record Group(
            @NotNull @Size(min = 1, max = 100) List<@NotBlank @Size(max = 80) String> statementLineIds,
            @NotNull @Size(min = 1, max = 100) List<@NotBlank @Size(max = 80) String> ledgerLineIds,
            @Pattern(regexp = "MANUAL|SUGGESTED") String kind,
            @Size(max = 400) String rule,
            @Min(0) @Max(100) Integer score) {}

    public record Match(@NotNull @Size(min = 1, max = 200) List<@Valid @NotNull Group> groups) {}

    /**
     * A journal for an unmatched statement line: CHARGE (money out to {@code BANK_CHARGES}), INTEREST (money in from
     * {@code INTEREST_INCOME}) or OTHER (against {@code account}). Dated {@code postingDate} (default: the statement
     * line's date).
     */
    public record LineJournal(
            @NotBlank @Pattern(regexp = "CHARGE|INTEREST|OTHER")
            String kind,

            @Size(max = 80) String account,
            @Pattern(regexp = DATE) String postingDate,
            @Size(max = 400) String narration) {}

    /**
     * A reconciliation as of {@code endDate}; {@code statementBalance} is the closing balance printed on the bank
     * statement for that date (optional when the imported lines carry a running balance).
     */
    public record Reconciliation(
            @NotBlank @Pattern(regexp = DATE) String endDate,
            @Digits(integer = 12, fraction = 2) BigDecimal statementBalance) {}

    /** The reason of a deletion, return or reopening (kept in the audit trail). */
    public record Reason(@NotBlank @Size(min = 5, max = 400) String reason) {}
}
