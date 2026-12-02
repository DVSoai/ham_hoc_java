create table users (
  id              uuid primary key,
  email           varchar(255),
  password_hash   varchar(255),
  display_name    varchar(80),
  role            varchar(16) not null default 'learner'
                  check (role in ('learner', 'editor', 'admin')),
  is_guest        boolean not null,
  status          varchar(16) not null default 'active'
                  check (status in ('active', 'locked', 'deleted')),
  timezone        varchar(40) not null default 'Asia/Ho_Chi_Minh',
  created_at      timestamptz not null,
  last_active_at  timestamptz
);
create unique index users_email_uq on users (lower(email)) where email is not null;

create table devices (
  id            uuid primary key,
  user_id       uuid not null references users (id) on delete cascade,
  platform      varchar(10) not null check (platform in ('android', 'ios')),
  push_token    varchar(512),
  app_version   varchar(20),
  last_seen_at  timestamptz not null
);
create index devices_user_idx on devices (user_id);

create table refresh_tokens (
  id           uuid primary key,
  user_id      uuid not null references users (id) on delete cascade,
  device_id    uuid not null references devices (id) on delete cascade,
  token_hash   char(64) not null unique,
  expires_at   timestamptz not null,
  revoked_at   timestamptz,
  replaced_by  uuid references refresh_tokens (id),
  created_at   timestamptz not null
);
create index refresh_tokens_device_idx on refresh_tokens (device_id);

create table user_settings (
  user_id           uuid primary key references users (id) on delete cascade,
  active_course_id  uuid,
  daily_goal_xp     int not null default 20,
  reminder_enabled  boolean not null default true,
  reminder_time     time not null default '20:00',
  sound_enabled     boolean not null default true
);

create table user_stats (
  user_id          uuid primary key references users (id) on delete cascade,
  total_xp         int not null default 0,
  streak_current   int not null default 0,
  streak_best      int not null default 0,
  last_streak_day  date
);

create table wallets (
  user_id           uuid primary key references users (id) on delete cascade,
  gems              int not null default 0 check (gems >= 0),
  hearts            int not null default 5 check (hearts >= 0),
  hearts_max        int not null default 5,
  hearts_synced_at  timestamptz not null,
  updated_at        timestamptz not null
);