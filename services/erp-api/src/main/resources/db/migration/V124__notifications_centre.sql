-- V124 (Phase B5, MB-20a e-mail + MB-20b SMS/WhatsApp): the notifications centre. Per-workspace sender details and
-- event toggles, editable templates in English, Sinhala and Tamil, the delivery log, opt-outs, customer language
-- preferences and the development inbox. Provider credentials never enter the database: the API reads them from the
-- environment or the config tree only (lk.dexlanka.erp.notifications.NotificationChannels).

-- One row per workspace, created on the first save. No row = the defaults below.
CREATE TABLE notification_settings (
  tenant_id text PRIMARY KEY REFERENCES tenants(id),
  sender_name text CHECK (sender_name IS NULL OR length(btrim(sender_name)) BETWEEN 1 AND 60),
  sms_sender_id text CHECK (sms_sender_id IS NULL OR sms_sender_id ~ '^[A-Za-z0-9][A-Za-z0-9 .-]{0,10}$'),
  reply_to text CHECK (reply_to IS NULL OR length(reply_to) BETWEEN 3 AND 254),
  default_language text NOT NULL DEFAULT 'en' CHECK (default_language IN ('en', 'si', 'ta')),
  owner_phone text CHECK (owner_phone IS NULL OR owner_phone ~ '^\+[1-9][0-9]{7,14}$'),
  owner_email text CHECK (owner_email IS NULL OR length(owner_email) BETWEEN 3 AND 254),
  summary_time time NOT NULL DEFAULT '21:00',
  reminder_time time NOT NULL DEFAULT '10:00',
  sms_hourly_limit integer NOT NULL DEFAULT 200 CHECK (sms_hourly_limit BETWEEN 1 AND 10000),
  whatsapp_hourly_limit integer NOT NULL DEFAULT 200 CHECK (whatsapp_hourly_limit BETWEEN 1 AND 10000),
  email_hourly_limit integer NOT NULL DEFAULT 500 CHECK (email_hourly_limit BETWEEN 1 AND 10000),
  version integer NOT NULL DEFAULT 0 CHECK (version >= 0),
  updated_by text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);

ALTER TABLE notification_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_settings FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_settings
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Which events send on which channel. No row = off (every event is off until an administrator turns it on).
CREATE TABLE notification_event_channels (
  tenant_id text NOT NULL REFERENCES tenants(id),
  event_key text NOT NULL CHECK (event_key ~ '^[A-Z][A-Z0-9_]{1,47}$'),
  channel text NOT NULL CHECK (channel IN ('SMS', 'WHATSAPP', 'EMAIL')),
  enabled boolean NOT NULL DEFAULT false,
  updated_by text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, event_key, channel),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);

ALTER TABLE notification_event_channels ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_event_channels FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_event_channels
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- A workspace's own wording. No row = the built-in template (resources/notifications/templates.json). TEXT is the
-- SMS and WhatsApp text; EMAIL has a subject. whatsapp_template names an approved WhatsApp Business template whose
-- body parameters are this text's variables in order.
CREATE TABLE notification_templates (
  tenant_id text NOT NULL REFERENCES tenants(id),
  event_key text NOT NULL CHECK (event_key ~ '^[A-Z][A-Z0-9_]{1,47}$'),
  format text NOT NULL CHECK (format IN ('TEXT', 'EMAIL')),
  language text NOT NULL CHECK (language IN ('en', 'si', 'ta')),
  subject text CHECK (subject IS NULL OR length(btrim(subject)) BETWEEN 1 AND 200),
  body text NOT NULL CHECK (length(btrim(body)) BETWEEN 1 AND 5000),
  whatsapp_template text CHECK (whatsapp_template IS NULL OR whatsapp_template ~ '^[a-z0-9_]{1,120}$'),
  version integer NOT NULL DEFAULT 0 CHECK (version >= 0),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, event_key, format, language),
  CHECK ((format = 'EMAIL') = (subject IS NOT NULL)),
  CHECK (format = 'TEXT' OR whatsapp_template IS NULL),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);

ALTER TABLE notification_templates ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_templates FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_templates
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- The delivery log. dedupe_key makes every event and recipient send once. The address and the text are kept only
-- until the message is final (sent, failed or skipped); the log keeps the masked address and a per-workspace hash.
CREATE TABLE notification_messages (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  event_key text NOT NULL CHECK (event_key ~ '^[A-Z][A-Z0-9_]{1,47}$'),
  channel text NOT NULL CHECK (channel IN ('SMS', 'WHATSAPP', 'EMAIL')),
  audience text NOT NULL CHECK (audience IN ('CUSTOMER', 'OWNER', 'ACCOUNT', 'TEST')),
  source_type text CHECK (source_type IS NULL OR source_type ~ '^[A-Z][A-Z_]{1,40}$'),
  source_id text CHECK (source_id IS NULL OR length(source_id) <= 120),
  source_ref text CHECK (source_ref IS NULL OR length(source_ref) <= 120),
  dedupe_key text NOT NULL CHECK (length(dedupe_key) BETWEEN 1 AND 300),
  partner_id text,
  recipient text CHECK (recipient IS NULL OR length(recipient) BETWEEN 3 AND 254),
  recipient_hash text NOT NULL CHECK (recipient_hash ~ '^[0-9a-f]{64}$'),
  recipient_masked text NOT NULL CHECK (length(recipient_masked) BETWEEN 1 AND 80),
  language text NOT NULL CHECK (language IN ('en', 'si', 'ta')),
  subject text CHECK (subject IS NULL OR length(subject) <= 300),
  body text CHECK (body IS NULL OR length(body) <= 6000),
  whatsapp_template text CHECK (whatsapp_template IS NULL OR whatsapp_template ~ '^[a-z0-9_]{1,120}$'),
  template_values jsonb CHECK (template_values IS NULL OR jsonb_typeof(template_values) = 'array'),
  sensitive boolean NOT NULL DEFAULT false,
  status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RETRYING', 'SENT', 'FAILED', 'SKIPPED')),
  status_reason text CHECK (status_reason IS NULL OR status_reason ~ '^[A-Z][A-Z0-9_]{1,40}$'),
  attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  max_attempts integer NOT NULL DEFAULT 5 CHECK (max_attempts BETWEEN 1 AND 10),
  deferrals integer NOT NULL DEFAULT 0 CHECK (deferrals >= 0),
  next_attempt_at timestamptz,
  provider text CHECK (provider IS NULL OR length(provider) <= 40),
  provider_message_id text CHECK (provider_message_id IS NULL OR length(provider_message_id) <= 200),
  last_error text CHECK (last_error IS NULL OR length(last_error) <= 300),
  created_by text,
  created_at timestamptz NOT NULL DEFAULT now(),
  sent_at timestamptz,
  finished_at timestamptz,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, dedupe_key),
  CHECK (attempts <= max_attempts),
  CHECK ((status IN ('SENT', 'FAILED', 'SKIPPED')) = (finished_at IS NOT NULL)),
  CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
  CHECK (finished_at IS NULL OR (recipient IS NULL AND body IS NULL AND template_values IS NULL)),
  CHECK (finished_at IS NOT NULL OR (recipient IS NOT NULL AND body IS NOT NULL)),
  CHECK (status NOT IN ('FAILED', 'SKIPPED') OR status_reason IS NOT NULL),
  FOREIGN KEY (tenant_id, partner_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);

CREATE INDEX notification_messages_log ON notification_messages (tenant_id, created_at DESC, id DESC);
CREATE INDEX notification_messages_sent ON notification_messages (tenant_id, channel, sent_at) WHERE status = 'SENT';
CREATE INDEX notification_messages_open ON notification_messages (tenant_id, status, next_attempt_at)
  WHERE finished_at IS NULL;

-- A final message never changes again; open ones only move forward.
CREATE FUNCTION protect_notification_message() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.finished_at IS NOT NULL THEN
    RAISE EXCEPTION 'Message % is final and cannot change', OLD.id;
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.event_key <> OLD.event_key
     OR NEW.channel <> OLD.channel OR NEW.dedupe_key <> OLD.dedupe_key OR NEW.recipient_hash <> OLD.recipient_hash
     OR NEW.created_at <> OLD.created_at OR NEW.attempts < OLD.attempts THEN
    RAISE EXCEPTION 'A message keeps its identity, recipient and attempt count';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER notification_message_guard BEFORE UPDATE ON notification_messages
  FOR EACH ROW EXECUTE FUNCTION protect_notification_message();

ALTER TABLE notification_messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_messages FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_messages
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Customers who asked not to be messaged, by a per-workspace hash of the normalised phone number or e-mail address.
CREATE TABLE notification_opt_outs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  address_kind text NOT NULL CHECK (address_kind IN ('PHONE', 'EMAIL')),
  address_hash text NOT NULL CHECK (address_hash ~ '^[0-9a-f]{64}$'),
  address_masked text NOT NULL CHECK (length(address_masked) BETWEEN 1 AND 80),
  partner_id text,
  reason text CHECK (reason IS NULL OR length(btrim(reason)) BETWEEN 1 AND 200),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, address_hash),
  FOREIGN KEY (tenant_id, partner_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);

CREATE INDEX notification_opt_outs_recent ON notification_opt_outs (tenant_id, created_at DESC, id DESC);
CREATE INDEX notification_opt_outs_partner ON notification_opt_outs (tenant_id, partner_id) WHERE partner_id IS NOT NULL;

ALTER TABLE notification_opt_outs ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_opt_outs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_opt_outs
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- A customer's message language. No row = the workspace's default language.
CREATE TABLE notification_customer_prefs (
  tenant_id text NOT NULL REFERENCES tenants(id),
  partner_id text NOT NULL,
  language text NOT NULL CHECK (language IN ('en', 'si', 'ta')),
  updated_by text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, partner_id),
  FOREIGN KEY (tenant_id, partner_id) REFERENCES partners(tenant_id, id),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);

ALTER TABLE notification_customer_prefs ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_customer_prefs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_customer_prefs
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- The development provider's mailbox (demo and development only): what a real provider would have received.
CREATE TABLE notification_dev_inbox (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  message_id text NOT NULL,
  channel text NOT NULL CHECK (channel IN ('SMS', 'WHATSAPP', 'EMAIL')),
  recipient text NOT NULL CHECK (length(recipient) BETWEEN 3 AND 254),
  sender text CHECK (sender IS NULL OR length(sender) <= 120),
  subject text CHECK (subject IS NULL OR length(subject) <= 300),
  body text NOT NULL CHECK (length(body) <= 6000),
  whatsapp_template text,
  provider_message_id text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, message_id),
  FOREIGN KEY (tenant_id, message_id) REFERENCES notification_messages(tenant_id, id)
);

CREATE INDEX notification_dev_inbox_recent ON notification_dev_inbox (tenant_id, created_at DESC, id DESC);

ALTER TABLE notification_dev_inbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_dev_inbox FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_dev_inbox
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
