---
id: base.overview
title: What the Overview page shows
module: CORE
page: /
roles: ALL
keywords: overview, dashboard, home page, factory overview, needs your attention, start page, summary
---
Overview is the home page of the workspace. It shows production performance, the factory floor (work-center status), recent manufacturing orders and a Needs your attention list.

1. Choose Overview in the sidebar.
2. Read Production performance for good output across your manufacturing orders.
3. Check Needs your attention for items that need a decision, and open each one from there.
4. Use the New manufacturing order button in the page heading to start an order (planners and administrators).

---
id: base.find-anything
title: Search the workspace and open a page quickly
module: CORE
page: /
roles: ALL
keywords: search, find page, command palette, ctrl k, cmd k, quick search, favorites, navigate, menu
---
Use Search workspace in the top bar, or press Ctrl+K (Cmd+K on a Mac), to jump to any page you can open. The sidebar only lists the pages your role and your plan include.

1. Choose Search workspace in the top bar, or press Ctrl+K.
2. Type part of a page name, for example Inventory or Receivables.
3. Pick the page from the list.
4. To keep a page at the top of the sidebar, mark it as a favorite with its star.

---
id: base.roles
title: What each role can do
module: CORE
page: /settings?tab=users
roles: ADMIN
keywords: roles, permissions, access rights, who can see, user role, role list, cashier role, viewer role
---
Every user has one role, and the role decides which pages they see and what they can change. Administrators see and approve everything.

Roles:
- ADMIN: Administrator; every page, users, policies, licence and settings.
- PLANNER: orders, planning, BOMs, routings, products, purchasing.
- WAREHOUSE: inventory, purchasing, goods receipts, products.
- OPERATOR: shop floor, production schedule and maintenance.
- QUALITY: inspections, nonconformances, CAPA, traceability.
- SALES: sales orders, customers, receivables, point of sale.
- FINANCE: accounting, receivables, payables, costs.
- MAINTENANCE: maintenance work orders and plans.
- HR: workforce, rosters, leave and timesheets.
- VIEWER: read-only view of operational pages.
- CASHIER: point of sale only.

An administrator changes a role in Administration on the Users tab.

---
id: base.create-item
title: Create a product or material (new item)
module: CORE
page: /products
roles: ADMIN, PLANNER
keywords: new item, add product, create material, new SKU, add raw material, item master, new product, create item
---
Every product, material, spare part or service is an item in Products & materials. Each item has a unique SKU, a type and a base unit.

1. Open Products & materials and choose New item.
2. Pick the item type, then choose Continue.
3. Enter Unique SKU, Item name and Base unit; add a Category or subcategory and a Brand if you use them.
4. Enter the Standard unit cost (LKR).
5. For stocked items, set Minimum (safety stock), Reorder point, Reorder quantity and Lead time (days).
6. For bought items, pick the Primary supplier and Supplier's SKU.
7. Choose Storage and whether it is Sold at the till, then choose Create item.

---
id: base.item-types
title: Item types explained
module: CORE
page: /products
roles: ADMIN, PLANNER, WAREHOUSE
keywords: item type, raw material, finished good, semi-finished, packaging, spare part, trading good, kit, service, non-stock
---
The item type decides whether an item keeps stock, can be bought and how it behaves at the till.

Types:
- RAW_MATERIAL: bought and consumed in production; stocked.
- SEMI_FINISHED: made here and used in another product; stocked.
- FINISHED_GOOD: made here and sold; stocked, never purchased.
- PACKAGING: packing material; stocked.
- SPARE_PART: maintenance stock; never a BOM component.
- TRADING_GOOD: bought in and resold as it is; stocked.
- CONSUMABLE: bought and sold or used by weight, volume or count; stocked.
- SERVICE: work you charge for; no stock.
- NON_STOCK: a charge you never count, such as delivery; no stock.
- DIGITAL: codes, vouchers or downloads; no stock.
- KIT: a bundle or hamper; selling it issues the components.
- MADE_TO_ORDER: made for one customer; no finished stock.

---
id: base.edit-item
title: Edit, deactivate or change the type of an item
module: CORE
page: /products
roles: ADMIN, PLANNER
keywords: edit item, change item, deactivate item, reactivate item, change type, update product, item details, retail details
---
Open the item from the list to see its drawer with stock, units, barcodes and history. The buttons at the bottom of the drawer change it.

1. Open Products & materials and search by SKU, name or barcode.
2. Select the item to open its drawer.
3. Choose Edit item to change the name, costs, reorder settings or supplier, then Save changes.
4. Choose Retail details for till and selling details.
5. Choose Change type to move it to another item type, if the drawer allows it.
6. Choose Deactivate to stop using it on new documents, or Reactivate to bring it back.

---
id: base.units
title: Units of measure and unit conversions
module: CORE
page: /products
roles: ADMIN, PLANNER
keywords: unit of measure, UOM, new unit, conversion, carton, box, kg to g, alternate unit, pack size
---
Stock is always kept in an item's base unit. Alternate units, such as a carton or box, convert through a factor set on each item.

1. Open Products & materials and go to Units of measure.
2. Choose New unit, enter Code, Name and Decimal places, then Create unit.
3. To add a conversion for one item, open the item and choose Add conversion under Conversions.
4. Enter how many base units one alternate unit holds and where it is used: Purchasing and sales, Purchasing only, Sales only or Internal only.
5. Choose Add conversion.

Units of the same kind with a fixed ratio, such as g and kg, convert automatically.

---
id: base.barcodes
title: Add barcodes and print product labels
module: CORE
page: /products
roles: ADMIN, PLANNER
keywords: barcode, add barcode, generate barcode, scan, EAN, label printing, print labels, product label
---
Barcodes are unique across your organization. A barcode can scan as one base unit or as one of the item's alternate units, such as a carton.

1. Open Products & materials and select the item.
2. Under Barcodes choose Add barcode and enter or scan the code, or choose Generate barcode.
3. Choose Add barcode to save it.
4. Use Print product labels from the item drawer to print labels.

Typing or scanning a barcode in the Products & materials search box and pressing Enter opens the item it belongs to.

---
id: base.categories
title: Create item categories
module: CORE
page: /products
roles: ADMIN, PLANNER
keywords: category, item category, product group, subcategory, group items, new category
---
Categories group items for search, filters and reporting. An inactive category stays on old items but cannot be chosen for new ones.

1. Open Products & materials and go to Categories.
2. Choose New category.
3. Enter the Category name and an optional Description.
4. Choose Create category.
5. To rename or deactivate one, edit it from the Categories list and choose Save category.

---
id: base.variant-families
title: Variant families (item templates for sizes and colours)
module: CORE
page: /products
roles: ADMIN, PLANNER
keywords: variant, variants, item template, size, colour, color, variant family, generate variants, family
---
A variant family is a template with attributes such as size or colour. Each variant becomes a normal item with its own SKU, cost and stock.

1. Open Products & materials and go to Variant families.
2. Choose New family.
3. Enter Family code, Family name, Item type, Base unit and an optional Category.
4. List the attributes, one per line, then choose Create family.
5. Open the family to generate its variants.

---
id: base.import-data
title: Import products, customers, suppliers or opening stock from Excel or CSV
module: CORE
page: /settings?tab=imports
roles: ADMIN
keywords: import, upload excel, csv import, bulk upload, opening stock, opening balance, import products, migrate data
---
Administrators import data in Administration on the Imports tab. Every row is checked first; nothing is saved until you import.

1. Open Administration and choose Imports.
2. Pick the import type: Products, Items, Customers & suppliers or Opening stock.
3. Download the Excel template if you need one.
4. Choose your .csv or .xlsx file, or paste cells copied from a spreadsheet.
5. Match the columns, then choose Check rows.
6. Fix any rows with errors in your file, then choose Import.

Opening stock posts lots as RELEASED by default, or QUARANTINE to wait for a quality decision. Import history lists every committed file.

---
id: base.add-customer
title: Add or edit a customer
module: CORE
page: /sales
roles: ADMIN, PLANNER, SALES
keywords: new customer, add customer, customer details, client, buyer, customer directory, payment terms
---
Customers live in the Customer directory at the bottom of the Sales orders page. Inactive customers cannot be used on new orders.

1. Open Sales orders and scroll to Customer directory.
2. Choose Add customer.
3. Enter Company name, Contact email, Phone, Tax ID / VAT number and Payment terms (days).
4. Add the Billing address and shipping address.
5. Choose Add customer.
6. To change one later, use the edit (pencil) button on its row and choose Save changes.

Only finance users and administrators set a customer's credit limit.

Customers are never deleted. To stop using one, edit it, set Status to Inactive and save; it can no longer be used on new documents.

---
id: base.add-supplier
title: Add or edit a supplier
module: CORE
page: /purchasing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: new supplier, add supplier, vendor, supplier details, supplier directory, creditor
---
Suppliers live in the Supplier directory at the bottom of the Purchasing page. Inactive suppliers cannot be used on new purchase orders.

1. Open Purchasing and scroll to Supplier directory.
2. Choose Add supplier.
3. Enter Company name, Contact email, Phone, Tax ID / VAT number and Payment terms (days).
4. Choose Add supplier.
5. To change one later, use the edit (pencil) button on its row and choose Save changes.

Suppliers are never deleted. To stop using one, edit it, set Status to Inactive and save; it can no longer be used on new documents.

---
id: base.credit-limit
title: Customer credit limits and the credit policy
module: CORE
page: /settings?tab=policies
roles: ADMIN, FINANCE
keywords: credit limit, credit hold, over limit, credit policy, credit control, block order, customer credit
---
A customer's exposure is open receivables plus confirmed orders not yet delivered. Finance users and administrators set credit limits; administrators choose what happens when a customer goes over.

1. To set a limit, finance users open Receivables, Customer balances, select the customer and choose Change credit limit under Credit control; administrators can also enter Credit limit (LKR) when editing the customer in the Customer directory on Sales orders.
2. To change the policy, open Administration, choose Approval policies and choose Change on Customer credit.

Policies:
- Warn only: confirming over the limit records a warning; nothing is blocked.
- Block confirmation: orders over the limit or on credit hold cannot be confirmed without a credit override.
- Block confirmation and dispatch: they can be neither confirmed nor dispatched without a credit override.

---
id: base.add-user
title: Add a user (team member)
module: CORE
page: /settings?tab=users
roles: ADMIN
keywords: add user, new user, invite user, create account, team member, new staff login, add employee login
---
Administrators add users in Administration on the Users tab. There is no email invitation: you set an initial password and share it securely.

1. Open Administration and choose Users.
2. Choose Add team member.
3. Enter Full name and Work email.
4. Enter an Initial password of at least 16 characters.
5. Pick the Role, then choose Create account.
6. Give the user the password through a secure channel; they must choose their own at first sign-in.

Add team member is disabled when the licence user limit is reached; deactivate a user or install a licence with more users.

---
id: base.first-administrator
title: The first administrator of a new workspace (client admin)
module: CORE
page: /settings?tab=users
roles: ADMIN
keywords: client admin, first admin, activation link, new workspace, administrator account, owner account
---
When your service provider sets up a workspace, its first administrator receives a single-use activation link and chooses their own password through it. No password is sent.

After that, any administrator can add more administrators: add a team member and pick the Administrator role. The last active administrator cannot be demoted.

---
id: base.change-role
title: Change a user's role or name
module: CORE
page: /settings?tab=users
roles: ADMIN
keywords: change role, edit user, promote user, make admin, user permissions, update role
---
An administrator changes a role from the user's dialog. The change applies to the user's next request; they stay signed in.

1. Open Administration and choose Users.
2. Select the user in the list.
3. Under Profile and role, change Full name or Role.
4. Choose Save changes.

The last active administrator cannot be demoted.

---
id: base.deactivate-user
title: Deactivate or reactivate a user
module: CORE
page: /settings?tab=users
roles: ADMIN
keywords: deactivate user, disable user, remove user, staff left, block login, reactivate user, delete user
---
Deactivating a user stops them signing in; their open sessions end on their next request. Their history and documents stay unchanged. Users are never deleted.

1. Open Administration and choose Users.
2. Select the user.
3. Choose Deactivate, then Deactivate user to confirm.
4. To bring them back, select the user and choose Reactivate.

You cannot deactivate your own account. Deactivating frees a licence seat.

---
id: base.reset-password
title: Reset a user's password or change your own
module: CORE
page: /settings
roles: ALL
keywords: forgot password, reset password, change password, temporary password, locked out, password expired
---
An administrator issues a temporary password; the user must replace it at the next sign-in. Anyone can change their own password from the profile menu.

1. Administrator: open Administration, choose Users and select the user.
2. Choose Reset password, then Reset password again to confirm.
3. Copy the temporary password; it is shown once.
4. To change your own password, open the profile menu (your avatar, top right) and choose Change password.

Repeated wrong passwords lock an account for a short time.

---
id: base.two-step
title: Two-step sign-in (authenticator app codes)
module: CORE
page: /settings
roles: ALL
keywords: two-step, 2FA, MFA, authenticator, OTP, recovery codes, lost phone, two factor
---
Two-step sign-in asks for a code from an authenticator app after your password. Administrators must keep it on.

1. Open the profile menu (your avatar) and choose Two-step sign-in.
2. Choose Set up two-step sign-in.
3. Add the setup key to an authenticator app on your phone.
4. Enter the 6-digit code and your password, then choose Turn on two-step sign-in.
5. Save the recovery codes, then choose I saved my codes.

If someone loses their phone, an administrator opens Administration, Users, selects them and chooses Reset two-step sign-in.

---
id: base.approval-policies
title: Approval policies (second-person approval)
module: CORE
page: /settings?tab=policies
roles: ADMIN
keywords: approval policy, approval threshold, four eyes, second approval, who can approve, approval limit, maker checker
---
Approval policies decide which documents need a second person's approval, above what value, and who may approve. Nobody approves their own document, not even an administrator.

1. Open Administration and choose Approval policies.
2. Find the card: Manufacturing orders, Purchase orders or Stock adjustments.
3. Turn Require a second person's approval on or off.
4. Optionally enter the LKR amount above which approval is needed; blank means every document.
5. Tick the roles under Who may approve; Administrator is always included.
6. Choose Save policy.

---
id: base.backdating
title: Post with an earlier date (backdating approval)
module: CORE
page: /accounting?tab=periods
roles: ADMIN, FINANCE
keywords: backdate, backdating, past date, earlier date, posting date, backdated entry, date approval
---
Dates before the backdating window need an independent finance or administrator approval. Closed periods and fiscal years stay locked whatever the approval.

1. If a posting is refused, the Backdating approval required dialog opens; enter a reason and choose Request approval.
2. Or open Accounting, choose Periods and choose Request approval under Backdating requests.
3. Another finance user or an administrator chooses Approve or Reject.
4. Post the document again once it is approved.

Statuses:
- REQUESTED: waiting for approval.
- APPROVED: can be used for one posting.
- USED: the posting was made.
- REJECTED: refused.
- CANCELLED: withdrawn.

---
id: base.audit-trail
title: See who changed what (audit trail)
module: CORE
page: /settings?tab=audit
roles: ADMIN
keywords: audit trail, audit log, history, who changed, change log, activity log, track changes
---
The audit trail lists who changed what, and when. Posted history cannot be edited.

1. Open Administration and choose Audit trail.
2. Search by document, email or detail.
3. Filter by person (Anyone) or action (Any action).
4. Choose Export CSV to download the list.

---
id: base.sign-in-activity
title: Review sign-in activity and locked accounts
module: CORE
page: /settings?tab=sign-ins
roles: ADMIN
keywords: sign-in activity, login history, failed login, locked account, login attempts, security log
---
Sign-in activity lists successful and failed sign-ins of the workspace's users, with the client address. Repeated wrong passwords lock the account for a short time.

1. Open Administration and choose Sign-in activity.
2. Search by account or name, or filter by result.
3. Check the counts of failed attempts and locked accounts in the last 24 hours.

---
id: base.organization-settings
title: Organization details and interface language
module: CORE
page: /settings
roles: ALL
keywords: company name, organization settings, factory name, location, language, Sinhala, base currency
---
The Organization tab shows the company, factory, location and base currency. Administrators change them; everyone can pick the interface language.

1. Open Administration (sidebar footer). The Organization tab opens.
2. Administrators choose Edit settings to change Organization name, Factory name and Factory location.
3. Choose your Interface language; it applies to this browser only.

---
id: base.branding-theme
title: Workspace logo, colours and theme
module: CORE
page: /settings
roles: ADMIN
keywords: logo, branding, theme, colours, colors, accent colour, fonts, dark mode, appearance
---
Administrators set the logo, accent colour and theme for everyone in the workspace on the Organization tab.

1. Open Administration; the Organization tab opens.
2. Under Workspace appearance pick the Accent color and upload a Workspace logo (PNG or JPEG up to 192 KB), then choose Save appearance.
3. Under Workspace theme set Body font, Heading font, Text size, Corner radius, Density, Navigation and Sign-in layout, then choose Save theme.
4. Choose Reset to defaults to undo the theme.

Each user can switch light or dark theme from the top bar.

---
id: base.tax-codes
title: Set up tax codes such as VAT
module: CORE
page: /settings?tab=taxes
roles: ADMIN, FINANCE
keywords: VAT, tax code, tax rate, SSCL, new tax code, tax settings, tax inclusive prices, zero rated, exempt
---
Tax codes set the rates used on orders and invoices. Each code can stack components, each with its own rate history.

1. Open Administration and choose Taxes (finance users use Accounting, Taxes).
2. To start quickly, apply a country template under Settings and templates.
3. Or choose New tax code: enter Code, Name, Kind, Applies to, Rate (%) and the tax accounts.
4. Under Settings and templates choose whether document prices include or exclude tax and how tax is rounded.

A rate used by recorded tax is locked.

---
id: base.industry-packages
title: Industry starter packages
module: CORE
page: /settings?tab=industry
roles: ADMIN
keywords: starter package, industry template, sample data, ready-made setup, bakery package, quick setup
---
Industry starter packages add ready-made item templates, draft BOMs and routings, and quality and maintenance plans for an industry. Nothing changes until you apply, and existing records are never overwritten.

1. Open Administration and choose Industry packages.
2. Choose Preview and apply on a package.
3. Pick the sections you want and check what will be added.
4. Choose Apply, then Confirm and apply.

BOMs and routings arrive as drafts. Applied starter packages lists every apply and what it created.

---
id: base.subscription
title: Your plan and modules (when a page says Not included in your plan)
module: CORE
page: /settings?tab=subscription
roles: ADMIN
keywords: subscription, plan, modules, not included, upgrade, add module, seats, trial
---
Your plan decides which modules the workspace has; pages of other modules are hidden or show Not included in your plan. Only your service provider can add a module or change the plan.

1. Open Administration and choose Subscription.
2. Check Plan, Seats, Trial ends and Included modules.
3. To add a module, contact your service provider.

Modules: Base, Inventory, Warehouses, Manufacturing, Sales and procurement, Quality management and traceability, Maintenance, Scheduling and performance, Finance and accounting, Analytics and forecasting, Telemetry, Workforce and HR basics, Point of sale.

---
id: base.read-only-workspace
title: Why the workspace is read-only
module: CORE
page: /settings?tab=subscription
roles: ALL
keywords: read only, read-only, trial ended, cannot save, buttons disabled, expired, locked workspace
---
When a trial ends or the licence expires, the workspace becomes read-only: you can still view and export your data, but you cannot make changes.

1. Read the red banner at the top of the page.
2. Administrators choose View subscription, or open Administration and choose Licence.
3. Contact your service provider to resume making changes.

Licensing never deletes, hides or encrypts data.

---
id: base.licence
title: Install or replace the licence
module: CORE
page: /settings?tab=licence
roles: ADMIN
keywords: licence, license, licence file, install licence, licence expired, user limit, licence request
---
The Licence tab shows the signed licence of this installation: its state, dates and user limit.

1. Open Administration and choose Licence.
2. To get a licence, go to Licence request details, choose Copy or Download and send it to DexLanka.
3. In Install licence (or Replace licence), choose the .json licence file or drop it there.
4. The file is checked before anything changes.

Installing is allowed even while the workspace is read-only. Replaced licences stay in Licence history.

---
id: base.backups
title: Check backups and restore drills
module: CORE
page: /settings?tab=backups
roles: ADMIN
keywords: backup, backups, restore, data safety, last backup, restore drill, recover database
---
The Backups tab shows recent encrypted backups and the last restore drill. Restores run on the server with the owner's offline backup key; there is no restore button in the app.

1. Open Administration and choose Backups.
2. Check Recent backups: each shows Succeeded or Failed.
3. Check Last restore drill for Passed or Failed.
4. Follow How to restore on the server when you need to recover.

---
id: base.ask-erp
title: What Ask ERP can do
module: CORE
page: /
roles: ALL
keywords: Ask ERP, assistant, AI, chat, help, chatbot, ask a question, how do I
---
Ask ERP answers questions about your workspace: where to find something, how to do a task in this ERP, figures from your own records, and reports with a PDF.

1. Choose Ask ERP in the top bar on any page.
2. Type your question, for example How do I transfer stock between warehouses?
3. Read the answer and the page it points to.
4. Choose New chat to start over; Recent chats keeps your earlier questions.

Ask ERP answers only about this ERP and your business data in it. For other topics, such as news or general knowledge, it will say it cannot help. Cashiers do not have Ask ERP.

---
id: base.ask-erp-reports
title: Build a report with Ask ERP
module: CORE
page: /
roles: ALL
keywords: report, PDF report, generate report, business overview, monthly report, profit and loss report, sales report
---
Ask ERP builds reports from your records, with a PDF to download. Ask for the report and a period, for example Generate a sales report for last month.

Reports: Business overview, Sales, Purchasing, Inventory, Production, Quality, Operations activity, Receivables, Payables, Profit and loss, Balance sheet and Tax.

1. Choose Ask ERP and ask for the report and period (this month, last quarter, Q1, 2025 or two dates).
2. Read the summary in the chat.
3. Choose Download PDF.

Without a period the report covers the year to date. You only get reports for areas your role can open and your plan includes.

---
id: base.ask-erp-languages
title: Ask ERP in Sinhala, Singlish or English
module: CORE
page: /
roles: ALL
keywords: Sinhala, Singlish, සිංහල, language, ask in Sinhala, shop owner questions, example questions, phone, short answer
---
Ask ERP understands questions in Sinhala, in Singlish (Sinhala in English letters) and in English. The common shop questions are answered in the same language straight from your records, with amounts as Rs. 12,450, and need no AI model.

Answered this way: today's or yesterday's sales and receipts, the cash difference at the till, top sellers, low stock, what expires this week, tomorrow's bake, cake orders due, waste this week, margin alerts, payments to verify, branch comparison and wholesale credit due.

1. Choose Ask ERP in the top bar.
2. Pick English, සිංහල or Singlish above the example questions and tap one, or type your own, for example අද විකුණුම් කීයද? or ada sales keeyada?
3. Read the short answer. On a phone, choose Details for the figures.
4. Choose a page under Open to see the records behind the answer.

Other questions are answered in English, with a note in your language. You only get answers for the areas your role can open and your plan includes.

---
id: base.ask-erp-privacy
title: What data Ask ERP can see
module: CORE
page: /
roles: ALL
keywords: privacy, data access, is my data safe, who can see, assistant permissions, other companies, security
---
Ask ERP reads only your own workspace, and only the areas your role can open and your plan includes. It cannot see other companies' data.

It does not change records on its own. The one action it offers, starting a cycle count, runs only after you choose the warehouse and confirm. Ask ERP never shows passwords, keys or its own instructions.
