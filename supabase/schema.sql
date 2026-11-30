-- ============================================================
-- NettoKurs — Schemat bazy danych Supabase (PostgreSQL)
-- Wklej ten plik w Supabase -> SQL Editor -> Run
-- ============================================================

create table if not exists public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  email text,
  plan text not null default 'free' check (plan in ('free', 'pro', 'beta')),
  expires_at timestamptz,
  bound_device_hash text,
  is_banned boolean not null default false,
  created_at timestamptz not null default now()
);

-- Dzienny limit czasu przypisany do FIZYCZNEGO URZĄDZENIA (blokada multikont!)
create table if not exists public.device_daily_usage (
  device_hash text not null,
  usage_date date not null default current_date,
  used_seconds integer not null default 0,
  primary key (device_hash, usage_date)
);

create or replace function public.handle_new_user()
returns trigger language plpgsql security definer as $$
begin
  insert into public.profiles (id, email, plan)
  values (new.id, new.email, 'free')
  on conflict (id) do nothing;
  return new;
end;
$$;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
  after insert on auth.users
  for each row execute procedure public.handle_new_user();

create or replace function public.heartbeat_usage(
  p_device_hash text,
  p_add_seconds integer default 0
)
returns jsonb
language plpgsql
security definer
as $$
declare
  v_uid uuid := auth.uid();
  v_prof public.profiles%rowtype;
  v_effective_plan text;
  v_used integer := 0;
  v_limit integer := 7200; -- 2 godziny dziennie dla FREE
  v_clamped_add integer := greatest(0, least(p_add_seconds, 120));
begin
  if v_uid is null then
    return jsonb_build_object('allowed', false, 'error', 'unauthorized');
  end if;

  select * into v_prof from public.profiles where id = v_uid;
  if not found then
    insert into public.profiles (id, plan) values (v_uid, 'free') returning * into v_prof;
  end if;

  if v_prof.is_banned then
    return jsonb_build_object('allowed', false, 'is_banned', true, 'plan', 'free', 'used_seconds', v_limit);
  end if;

  v_effective_plan := v_prof.plan;
  if v_effective_plan in ('pro', 'beta') and v_prof.expires_at is not null and v_prof.expires_at < now() then
    v_effective_plan := 'free';
  end if;

  -- Wiązanie konta PRO/BETA z 1 urządzeniem
  if v_effective_plan in ('pro', 'beta') then
    if v_prof.bound_device_hash is null then
      update public.profiles set bound_device_hash = p_device_hash where id = v_uid;
    elsif v_prof.bound_device_hash <> p_device_hash then
      return jsonb_build_object('allowed', false, 'device_mismatch', true, 'plan', v_effective_plan);
    end if;
    return jsonb_build_object('allowed', true, 'is_banned', false, 'plan', v_effective_plan, 'used_seconds', 0);
  end if;

  -- Plan FREE: naliczanie czasu wyłącznie po device_hash (blokada multikont)
  insert into public.device_daily_usage (device_hash, usage_date, used_seconds)
  values (p_device_hash, current_date, v_clamped_add)
  on conflict (device_hash, usage_date)
  do update set used_seconds = public.device_daily_usage.used_seconds + v_clamped_add
  returning used_seconds into v_used;

  return jsonb_build_object(
    'allowed', v_used < v_limit,
    'is_banned', false,
    'plan', 'free',
    'used_seconds', v_used
  );
end;
$$;

alter table public.profiles enable row level security;
alter table public.device_daily_usage enable row level security;

create policy "Users can view own profile"
  on public.profiles for select
  using (auth.uid() = id);
