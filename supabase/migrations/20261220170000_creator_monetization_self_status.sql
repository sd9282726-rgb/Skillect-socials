-- Creator-facing eligibility read. Exposes only the signed-in user's decision,
-- never verification documents, method, verifier identity, or audit metadata.
create or replace function public.get_my_creator_monetization_status()
returns table (
    verification_status text,
    eligible boolean
)
language sql
stable
security definer
set search_path = ''
as $$
    select
        coalesce(v.verification_status, 'unverified'),
        coalesce(
            v.verification_status = 'verified_18_plus'
            and v.age_verified_at is not null
            and p.date_of_birth is not null
            and p.date_of_birth <= (current_date - interval '18 years')::date,
            false
        )
    from (select auth.uid() as user_id) current_user
    left join public.profiles p on p.id = current_user.user_id
    left join public.creator_monetization_verifications v on v.creator_id = current_user.user_id
    where current_user.user_id is not null;
$$;

revoke all on function public.get_my_creator_monetization_status() from public, anon;
grant execute on function public.get_my_creator_monetization_status() to authenticated;

comment on function public.get_my_creator_monetization_status() is
    'Returns only the authenticated creator own monetization verification status and adult eligibility boolean.';
