# Notifications: setting up SMS, WhatsApp and e-mail (V124)

The notifications centre sends order updates, digital receipts, the owner's end-of-day summary, the owner's
shop-server offline alert (V126) and account e-mails.
Each channel has a provider chosen in the server's configuration. **Credentials come only from environment variables
or config-tree files.** They are never stored in the database, never shown in Administration → Notifications and never
logged. An administrator sees only whether a channel is ready and a non-secret detail, such as the mail host.

| Profile | Default providers |
| --- | --- |
| production (`application.yml`) | all `none`: nothing is sent until a provider is configured |
| demo (`application-demo.yml`) and tests | all `dev`: messages go to the development test inbox (Administration → Notifications → Test inbox) |

`dev` only works where `app.notifications.dev-inbox` is `true` (demo, tests). On a production server it counts as not
configured, so a forgotten `dev` cannot hide customers' messages in a table.

Which provider to buy is the owner's decision (D14); `docs/strategy/SERVICES_SRI_LANKA.md` lists low-cost options.

## E-mail over SMTP

| Variable | Meaning |
| --- | --- |
| `NOTIFY_EMAIL_PROVIDER` | `smtp` |
| `NOTIFY_EMAIL_FROM` | Sender address, e.g. `orders@example.lk` (the workspace's sender name is shown with it) |
| `NOTIFY_SMTP_HOST`, `NOTIFY_SMTP_PORT` | Mail server and port (default 587) |
| `NOTIFY_SMTP_SECURITY` | `starttls` (587, default), `ssl` (465) or `none` (a relay on the same computer only) |
| `NOTIFY_SMTP_USERNAME`, `NOTIFY_SMTP_PASSWORD` | Sign-in; sent only over TLS (or to a relay on the same computer) |
| `NOTIFY_SMTP_TIMEOUT` | Default `20s` |

The server checks the certificate's host name, requires STARTTLS when the server offers it, and never signs in over a
plain connection to another computer. Messages are UTF-8 so Sinhala and Tamil subjects and bodies arrive intact.

## SMS through an HTTP gateway

Most Sri Lankan SMS gateways take one HTTP request per message. The generic adapter builds it from templates:

| Variable | Meaning |
| --- | --- |
| `NOTIFY_SMS_PROVIDER` | `http` |
| `NOTIFY_SMS_HTTP_URL` | Gateway URL; `https://` required except for a gateway on the same computer |
| `NOTIFY_SMS_HTTP_METHOD` | `POST` (default), `GET` or `PUT` |
| `NOTIFY_SMS_HTTP_CONTENT_TYPE` | `application/json` (default) or `application/x-www-form-urlencoded` |
| `NOTIFY_SMS_HTTP_BODY` | Body template (empty for a `GET` gateway) |
| `NOTIFY_SMS_HTTP_AUTH_HEADER`, `NOTIFY_SMS_HTTP_AUTH_VALUE` | Optional header, e.g. `Authorization` and `Bearer {secret}` |
| `NOTIFY_SMS_HTTP_USER`, `NOTIFY_SMS_HTTP_SECRET` | Account name and key or password, used through `{user}`, `{secret}`, `{basic}` |
| `NOTIFY_SMS_HTTP_SUCCESS_PATTERN` | Optional regular expression the answer must contain to count as accepted |
| `NOTIFY_SMS_HTTP_ID_PATTERN` | Optional regular expression whose first group is the gateway's message id |
| `NOTIFY_SMS_HTTP_TIMEOUT` | Default `15s` |
| `NOTIFY_SMS_DEFAULT_SENDER_ID` | The sender ID registered with the gateway (a workspace's own in Administration wins) |

Placeholders, escaped for where they appear (URL-encoded in the URL and form bodies, JSON-escaped in JSON):
`{to}` (`+94771234567`), `{to_local}` (`0771234567`), `{to_digits}` (`94771234567`), `{from}` (sender ID), `{message}`,
`{reference}` (our message id), `{user}`, `{secret}`, `{basic}` (Base64 of `user:secret`). The URL or body must contain
`{message}` and one of the `{to…}` placeholders. Example body:

```text
{"user_id":"{user}","api_key":"{secret}","sender_id":"{from}","to":"{to_digits}","message":"{message}"}
```

An answer of 429 or 5xx is retried with backoff (30 s, 2 min, 10 min, 30 min; five attempts); any other non-2xx or a
missing success pattern fails the message at once. Errors in the log name the code only, never the URL, body or key.

**Sender ID:** Sri Lankan operators deliver alphanumeric sender IDs only after the business registers them through the
gateway (up to 11 characters). Until then the gateway's default sender is used.

## WhatsApp Cloud API

| Variable | Meaning |
| --- | --- |
| `NOTIFY_WHATSAPP_PROVIDER` | `cloud` |
| `NOTIFY_WHATSAPP_API_URL` | Default `https://graph.facebook.com/v21.0` |
| `NOTIFY_WHATSAPP_PHONE_NUMBER_ID` | The business phone number id from Meta's WhatsApp Manager |
| `NOTIFY_WHATSAPP_ACCESS_TOKEN` | A permanent system-user access token |
| `NOTIFY_WHATSAPP_TIMEOUT` | Default `15s` |

WhatsApp delivers business-started messages only from **templates Meta approved** for a verified business. Enter the
approved template's name on each WhatsApp template in Administration → Notifications → Templates; its body parameters
are the template's variables in the order they appear. Without a template name a plain text message is sent, which
WhatsApp accepts only within 24 hours of the customer's last message.

## Delivery rules (all providers)

- Messages are queued through the V87 outbox and V86 job runner, in the workspace of each message; a job without its
  workspace's context sends nothing.
- One message per event, channel and recipient (the same event never sends twice to the same address).
- Per workspace and channel hourly limits (Administration → Notifications → Setup); messages over the limit wait for the
  next hour, and fail as `RATE_LIMITED` after a day.
- Customers who opted out (customer directory → Messages, or Administration → Opt-outs) receive no customer messages.
- The delivery log keeps a masked address and a per-workspace hash. The full address and text are removed when a
  message is sent, failed or skipped.
