-- Paid creator assignments are a monetization feature and must remain 18+ only.
-- Community access stays 16+; this restriction applies only to paid assignments.
create or replace function private.guard_creator_assignment_adult()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_birth_date date;
begin
    if tg_op = 'UPDATE'
       and new.creator_id is not distinct from old.creator_id
       and new.status is not distinct from old.status
       and new.agreed_amount_minor is not distinct from old.agreed_amount_minor then
        return new;
    end if;

    select profile.date_of_birth
      into v_birth_date
      from public.profiles profile
     where profile.id = new.creator_id;

    if v_birth_date is null
       or v_birth_date > (current_date - interval '18 years')::date
       or not exists (
           select 1
             from public.creator_monetization_verifications verification
            where verification.creator_id = new.creator_id
              and verification.verification_status = 'verified_18_plus'
              and verification.age_verified_at is not null
       ) then
        raise exception 'Paid creator assignments are available only to verified creators aged 18 or older';
    end if;

    return new;
end;
$$;

revoke all on function private.guard_creator_assignment_adult() from public, anon, authenticated;

drop trigger if exists guard_creator_assignment_adult_before_write on public.creator_content_assignments;
create trigger guard_creator_assignment_adult_before_write
    before insert or update of creator_id, status, agreed_amount_minor
    on public.creator_content_assignments
    for each row execute function private.guard_creator_assignment_adult();

comment on function private.guard_creator_assignment_adult() is
    'Restricts paid content assignments to verified 18+ creators without changing Skillect community minimum age.';
