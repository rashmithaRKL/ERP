# Recommended services for Sri Lankan clients (research 25 December 2026)

Low cost, widely trusted, and usable from Sri Lanka. Prices are from vendor pages and comparison sites in
late 2026. **Confirm every price with the vendor before signing up**: several sources disagreed.

## Summary

| Need | Recommended | Why | Typical cost |
|---|---|---|---|
| SMS (cake ready, OTP, COD updates) | A local transactional SMS gateway: shortlist **Bloomwire**, **SMSGo**, **SMSlenz**; ask **Dialog eSMS** for an operator-direct quote | Local sender ID, delivery reports, LKR billing, no monthly fee | LKR 0.50–0.70 per SMS; sender ID one-off ≈ LKR 500–2,500 |
| WhatsApp (receipts, reminders) | **Meta WhatsApp Cloud API directly** (no reseller) | Sri Lanka has its own rate line since 1 Oct 2026; no reseller subscription | Utility/authentication ≈ USD 0.002 per message; 1,000 free service messages a month per number |
| E-mail (activation, password reset, invoices) | **Amazon SES** (Mumbai region); **Resend** free tier while small | Most trusted deliverability per rupee | SES ≈ USD 0.10–0.16 per 1,000; Resend ≈ 3,000 free a month |
| Online payments and cake deposits | **PayHere** (Lite plan to start) | Sampath-backed, cards + eZ Cash/mCash/Genie + LankaQR, sandbox for testing | ≈ 3.3% per transaction, no monthly fee on Lite (check current) |
| In-shop QR payments | **LankaQR** from the client's own bank (Sampath dynamic QR, ComBank) | National standard, lowest fees, money lands in the client's account | Bank merchant rate (usually below card rates) |
| Card payments in shop | The client's **bank terminal** (ComBank/PAYable, Sampath) used stand-alone; the till records the approval code | No public ECR API from banks; integration only on request from the bank's acquiring team | Bank merchant rate |
| Cloud server | One VPS in **Singapore** (DigitalOcean, Vultr or AWS Lightsail), 4 GB RAM | Closest well-supported region; predictable price | ≈ USD 12–24 a month |
| Backups off the server | **Cloudflare R2** or **Backblaze B2** | Cheap, reliable object storage for the encrypted nightly backup | R2 first 10 GB free; B2 ≈ USD 6 per TB |
| Domain | **.lk** or **.com.lk** from the LK Domain Registry (needs a Sri Lankan contact address), or a .com | Local trust | .lk ≈ USD 30 a year at the registry; .com.lk / .com ≈ USD 12 |
| DNS, HTTPS, permanent link | **Cloudflare free plan** with a **named tunnel** on your domain | Replaces the temporary trycloudflare link; free TLS and basic protection | Free |
| Uptime alerts | **UptimeRobot** free, or self-hosted **Uptime Kuma** | Alerts a named person (plan MB-14 acceptance) | Free |

## Starting cost for the first few clients

| Item | Monthly |
|---|---|
| Singapore VPS 4 GB | ≈ USD 24 (≈ LKR 7,200) |
| Backups (R2) | ≈ USD 0–2 |
| Domain (.lk, yearly ÷ 12) | ≈ USD 3 |
| Cloudflare, UptimeRobot | free |
| E-mail (SES) | under USD 1 |
| SMS, WhatsApp, card/PayHere fees | passed on to each client by usage |
| **Total fixed** | **≈ USD 27–30 a month (≈ LKR 8,000–9,000)** |

A shop that sends 1,000 SMS a month pays about LKR 500–700; 1,000 WhatsApp utility messages cost about USD 2.

## Owner actions (only the owner can do these)

1. Pick the SMS gateway after a quote from two shortlisted vendors plus Dialog; register a sender ID (for example `CAKERBAKER`).
2. Create a Meta Business account and verify it; add a WhatsApp number; approve message templates.
3. Open a PayHere merchant account (business registration needed) and ask the client's bank for LankaQR.
4. Choose the VPS provider and the domain; allow Docker Desktop on this Mac to test the server setup first.
5. Put each provider's keys only in the server's environment (never in the repository).

## How the system uses them

The notifications centre (V124) has a generic HTTP SMS adapter (any of the gateways above), a WhatsApp Cloud API
adapter and an SMTP/SES e-mail adapter, all off until configured. Payments (queue item B4) will add PayHere and
LankaQR records in sandbox mode first. Hosting follows `docs/operations/DEPLOY_ROLLBACK.md`.

## Sources

- SMS: [Text.lk](https://text.lk/), [SMSGo](https://smsgo.lk/sms-api-sri-lanka), [Bloomwire](https://www.bloomwire.lk/bulk-sms-gateway-api), [SMSlenz](https://smslenz.lk/), [SMSapi.lk](https://smsapi.lk/), [DigitalNext](https://www.digitalnext.lk/sms-gateway-api-bulk-sms-platform)
- WhatsApp: [go4whatsup Sri Lanka pricing](https://www.go4whatsup.com/sri-lanka/whatsapp-business-api-pricing/), [Sleekflow pricing](https://help.sleekflow.io/en_US/whatsapp/pricing), [Bloomwire WhatsApp guide](https://www.bloomwire.lk/blog/how-to-get-the-whatsapp-business-api-in-sri-lanka-step-by-step-guide-2026)
- E-mail: [Mailtrap comparison](https://mailtrap.io/blog/transactional-email-services/), [Courier SES vs Resend](https://www.courier.com/integrations/compare/amazon-ses-vs-resend), [free tiers 2026](https://hackceleration.com/labs/free/transactional-email)
- Payments: [websitehosting.lk gateways](https://websitehosting.lk/ecommerce/payment-gateways/), [Infinitude IPG comparison](https://infinitude.lk/blog/online-payments/best-payment-gateways-in-sri-lanka-2025-complete-guide-with-latest-pricing-fees/), [BR.LK gateways](https://br.lk/blog/payment-gateway-sri-lanka/), [LankaQR](https://en.wikipedia.org/wiki/LankaQR), [ComBank LankaQR POS](https://ft.lk/financial-services/ComBank-launches-first-LANKAQR-code-enabled-Android-POS-device-with-PAYable/42-705427), [Sampath and Paycorp](https://www.pressreader.com/sri-lanka/sunday-times-sri-lanka/20220130/282810719669605)
- Hosting: [HostAdvice Singapore VPS](https://hostadvice.com/vps/singapore/cheap/), [Asia VPS latency](https://1vps-o5g.pages.dev/best-vps-asia)
- Domain: [LK Domain Registry payments](https://domains.lk/domain-payments/), [.lk price comparison](https://domainoffer.net/tld/lk), [Dynadot .com.lk](https://www.dynadot.com/domain/com.lk)
- Cloudflare: [Quick Tunnels](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/do-more-with-tunnels/trycloudflare/), [Tunnel guide](https://flaviocopes.com/cloudflare-tunnel/)
