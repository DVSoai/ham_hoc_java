alter table users add column email_verified_at timestamptz;

drop index users_email_uq;
create unique index users_email_uq on users (lower(email))
  where email is not null and email_verified_at is not null;

-- Email identities from V2 did not establish ownership. Require verification again.
update users set is_guest = true
where status = 'active'
  and exists (select 1 from user_identities i where i.user_id = users.id and i.provider = 'email')
  and not exists (select 1 from user_identities i where i.user_id = users.id and i.provider <> 'email');
delete from user_identities where provider = 'email';

drop table password_resets;

create table email_codes (
  id uuid primary key,
  user_id uuid not null references users (id) on delete cascade,
  email varchar(255) not null,
  purpose varchar(6) not null check (purpose in ('verify', 'reset')),
  code_hash char(64) not null,
  attempts int not null default 0 check (attempts between 0 and 5),
  expires_at timestamptz not null,
  used_at timestamptz,
  created_at timestamptz not null
);
create index email_codes_account_history_idx on email_codes (user_id, purpose, created_at desc);
create index email_codes_address_history_idx on email_codes (email, purpose, created_at desc);

create table login_attempts (
  scope varchar(5) not null check (scope in ('email', 'ip')),
  subject varchar(255) not null,
  failed_attempts int not null check (failed_attempts between 1 and 10),
  window_started_at timestamptz not null,
  locked_until timestamptz,
  primary key (scope, subject)
);
