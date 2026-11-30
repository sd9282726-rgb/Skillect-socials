-- Ensure newly registered Android FCM tokens are visible to the push delivery worker.
create or replace function public.upsert_my_device_token(
  p_fcm_token text,
  p_platform text default 'android'
)
returns void
language plpgsql
security definer
set search_path = ''
as $function$
declare
  v_me uuid := auth.uid();
  v_platform text := coalesce(nullif(trim(p_platform), ''), 'android');
  v_token text := nullif(trim(p_fcm_token), '');
begin
  if v_me is null then
    raise exception 'Authentication required.';
  end if;
  if v_token is null then
    return;
  end if;

  insert into public.user_device_tokens(user_id, fcm_token, platform, updated_at)
  values (v_me, v_token, v_platform, now())
  on conflict (user_id, fcm_token) do update
    set platform = excluded.platform,
        updated_at = now();

  insert into public.device_tokens(user_id, token, platform, updated_at)
  values (v_me, v_token, v_platform, now())
  on conflict (platform, token) do update
    set user_id = excluded.user_id,
        updated_at = now();
end;
$function$;

revoke all on function public.upsert_my_device_token(text, text) from public, anon;
grant execute on function public.upsert_my_device_token(text, text) to authenticated;
