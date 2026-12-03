alter table users add column deleted_at timestamptz;

create table user_identities (
  id           uuid primary key,
  user_id      uuid not null references users (id) on delete cascade,
  provider     varchar(16) not null check (provider in ('email', 'google', 'apple')),
  provider_uid varchar(255) not null,
  email        varchar(255),
  unique (provider, provider_uid)
);
create index user_identities_user_idx on user_identities (user_id);
create unique index user_identities_email_user_uq on user_identities (user_id)
  where provider = 'email';

create table password_resets (
  id         uuid primary key,
  user_id    uuid not null references users (id) on delete cascade,
  token_hash char(64) not null unique,
  expires_at timestamptz not null,
  used_at    timestamptz
);
create index password_resets_pending_user_idx on password_resets (user_id)
  where used_at is null;
create index refresh_tokens_active_user_idx on refresh_tokens (user_id)
  where revoked_at is null;
