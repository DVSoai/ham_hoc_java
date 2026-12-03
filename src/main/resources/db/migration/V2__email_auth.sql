alter table users drop constraint users_status_check;
alter table users
  add constraint users_status_check check (status in ('pending', 'active', 'locked', 'deleted')),
  add column status_reason varchar(255),
  add column status_changed_at timestamptz,
  add column locked_until timestamptz,
  add column deleted_at timestamptz,
  add column email_verified_at timestamptz,
  add column locale varchar(10) not null default 'vi',
  add column updated_at timestamptz not null default now(),
  alter column is_guest set default true;

alter table users
  add constraint users_guest_has_no_login
    check (not is_guest or (email is null and password_hash is null)),
  add constraint users_email_only_when_verified
    check (email is null or email_verified_at is not null),
  add constraint users_deleted_releases_email
    check (status <> 'deleted' or (email is null and deleted_at is not null)),
  add constraint users_locked_has_reason
    check (status <> 'locked' or status_reason is not null);

create table user_identities (
  id uuid primary key,
  user_id uuid not null references users (id) on delete cascade,
  provider varchar(16) not null check (provider in ('email', 'google', 'apple')),
  provider_uid varchar(255) not null,
  email varchar(255),
  created_at timestamptz not null,
  last_used_at timestamptz,
  unique (provider, provider_uid),
  unique (user_id, provider)
);

create table email_codes (
  id uuid primary key,
  user_id uuid not null references users (id) on delete cascade,
  email varchar(255) not null,
  purpose varchar(20) not null check (purpose in ('verify_email', 'reset_password')),
  code_hash char(64) not null,
  password_hash varchar(255),
  attempts int not null default 0 check (attempts between 0 and 5),
  expires_at timestamptz not null,
  used_at timestamptz,
  created_at timestamptz not null
);
create index email_codes_pending_idx on email_codes (user_id, purpose) where used_at is null;
create index email_codes_rate_idx on email_codes (lower(email), created_at);
create index email_codes_user_history_idx on email_codes (user_id, created_at);
create index refresh_tokens_active_user_idx on refresh_tokens (user_id) where revoked_at is null;
create index users_deleted_at_idx on users (deleted_at) where status = 'deleted';
