begin;

create extension if not exists pgtap with schema extensions;
select plan(38);

select has_table('public', 'creator_monetization_verifications', 'creator verification table exists');
select has_table('public', 'creator_earning_entries', 'creator earning ledger exists');
select has_table('public', 'creator_payout_requests', 'creator payout requests exist');

select ok((select relrowsecurity from pg_class where oid = 'public.creator_monetization_verifications'::regclass), 'verification table has RLS enabled');
select ok((select relrowsecurity from pg_class where oid = 'public.creator_earning_entries'::regclass), 'earning ledger has RLS enabled');
select ok((select relrowsecurity from pg_class where oid = 'public.creator_payout_requests'::regclass), 'payout table has RLS enabled');

select ok(not has_function_privilege('anon', 'public.get_my_creator_monetization_status()', 'EXECUTE'), 'anonymous users cannot read creator status');
select ok(has_function_privilege('authenticated', 'public.get_my_creator_monetization_status()', 'EXECUTE'), 'signed-in creators can read their own status RPC');
select ok(not has_function_privilege('anon', 'public.admin_list_creator_payout_requests()', 'EXECUTE'), 'anonymous users cannot read admin payout queue');
select ok(has_function_privilege('authenticated', 'public.admin_list_creator_payout_requests()', 'EXECUTE'), 'authenticated role can call admin queue RPC which enforces admin claims');
select ok(not has_function_privilege('anon', 'public.admin_transition_creator_payout(uuid,text,text,text)', 'EXECUTE'), 'anonymous users cannot transition payouts');
select ok(has_function_privilege('authenticated', 'public.admin_transition_creator_payout(uuid,text,text,text)', 'EXECUTE'), 'authenticated role can call admin transition RPC which enforces admin claims');

-- All fixtures are synthetic and transaction-scoped. No real user or payment data is used.
insert into auth.users (id, aud, role, email, encrypted_password, email_confirmed_at, raw_app_meta_data, raw_user_meta_data)
values
 ('10000000-0000-4000-8000-000000000001', 'authenticated', 'authenticated', 'creator-one@test.invalid', '', now(), '{"provider":"email","providers":["email"]}', '{"display_name":"Creator One","username":"creator_one_test"}'),
 ('10000000-0000-4000-8000-000000000002', 'authenticated', 'authenticated', 'creator-two@test.invalid', '', now(), '{"provider":"email","providers":["email"]}', '{"display_name":"Creator Two","username":"creator_two_test"}'),
 ('10000000-0000-4000-8000-000000000003', 'authenticated', 'authenticated', 'underage@test.invalid', '', now(), '{"provider":"email","providers":["email"]}', '{"display_name":"Underage","username":"underage_test"}'),
 ('10000000-0000-4000-8000-000000000004', 'authenticated', 'authenticated', 'unverified@test.invalid', '', now(), '{"provider":"email","providers":["email"]}', '{"display_name":"Unverified","username":"unverified_test"}'),
 ('10000000-0000-4000-8000-000000000005', 'authenticated', 'authenticated', 'admin@test.invalid', '', now(), '{"provider":"email","providers":["email"],"role":"admin"}', '{"display_name":"Test Admin","username":"test_admin"}');

update public.profiles set date_of_birth = current_date - interval '25 years'
 where id in ('10000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000004', '10000000-0000-4000-8000-000000000005');
update public.profiles set date_of_birth = current_date - interval '17 years'
 where id = '10000000-0000-4000-8000-000000000003';

insert into public.creator_monetization_verifications (creator_id, verification_status, age_verified_at, verified_by)
values
 ('10000000-0000-4000-8000-000000000001', 'verified_18_plus', now(), '10000000-0000-4000-8000-000000000005'),
 ('10000000-0000-4000-8000-000000000002', 'verified_18_plus', now(), '10000000-0000-4000-8000-000000000005');

insert into public.creator_earning_entries (creator_id, earning_source, entry_kind, amount_minor, currency, description, created_by)
values
 ('10000000-0000-4000-8000-000000000001', 'platform_reward', 'credit', 10000, 'INR', 'Synthetic test reward', '10000000-0000-4000-8000-000000000005'),
 ('10000000-0000-4000-8000-000000000002', 'platform_reward', 'credit', 5000, 'INR', 'Synthetic test reward', '10000000-0000-4000-8000-000000000005');

set local role authenticated;
set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated","app_metadata":{"role":"user"}}';

select lives_ok(
 $$insert into public.creator_payout_requests (creator_id, payout_method, amount_minor, currency)
   values ('10000000-0000-4000-8000-000000000001', 'india_manual_upi', 7000, 'INR')$$,
 'verified adult creator can request payout within available balance'
);
select is((select eligible from public.get_my_creator_monetization_status()), true, 'eligible creator status RPC reports adult eligibility');
select throws_ok(
 $$insert into public.creator_payout_requests (creator_id, payout_method, amount_minor, currency)
   values ('10000000-0000-4000-8000-000000000001', 'india_manual_upi', 4000, 'INR')$$,
 'P0001', 'Requested payout exceeds the available balance',
 'reserved payout amount prevents over-withdrawal'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated","app_metadata":{"role":"user"}}';
select throws_ok(
 $$insert into public.creator_payout_requests (creator_id, payout_method, amount_minor, currency)
   values ('10000000-0000-4000-8000-000000000003', 'india_manual_upi', 100, 'INR')$$,
 'P0001', 'Creator payouts are available only to adults aged 18 or older',
 'under-18 creator cannot request payout'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000004","role":"authenticated","app_metadata":{"role":"user"}}';
select throws_ok(
 $$insert into public.creator_payout_requests (creator_id, payout_method, amount_minor, currency)
   values ('10000000-0000-4000-8000-000000000004', 'india_manual_upi', 100, 'INR')$$,
 'P0001', 'Creator monetization eligibility has not been verified',
 'adult without trusted verification cannot request payout'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated","app_metadata":{"role":"user"}}';
select lives_ok(
 $$insert into public.creator_payout_requests (creator_id, payout_method, amount_minor, currency)
   values ('10000000-0000-4000-8000-000000000002', 'india_manual_upi', 3000, 'INR')$$,
 'second verified creator can request their own payout'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated","app_metadata":{"role":"user"}}';
select is((select count(*) from public.creator_payout_requests), 1::bigint, 'creator sees only their own payout request');

select throws_ok(
 $$select * from public.admin_list_creator_payout_requests()$$,
 'P0001', 'Only active administrators can view creator payout requests',
 'ordinary signed-in user cannot read admin payout queue'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000005","role":"authenticated","app_metadata":{"role":"moderator"}}';
select throws_ok(
 $$select * from public.admin_list_creator_payout_requests()$$,
 'P0001', 'Only active administrators can view creator payout requests',
 'moderator role is not sufficient for financial operations'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000005","role":"authenticated","app_metadata":{"role":"admin"}}';
select is((select count(*) from public.admin_list_creator_payout_requests()), 2::bigint, 'trusted active admin can read payout queue');

select lives_ok(
 $$select public.admin_transition_creator_payout(
   (select id from public.creator_payout_requests where creator_id='10000000-0000-4000-8000-000000000001'),
   'approved', null, null)$$,
 'admin can approve requested payout'
);
select lives_ok(
 $$select public.admin_transition_creator_payout(
   (select id from public.creator_payout_requests where creator_id='10000000-0000-4000-8000-000000000001'),
   'processing', null, null)$$,
 'admin can mark approved payout processing'
);
select throws_ok(
 $$select public.admin_transition_creator_payout(
   (select id from public.creator_payout_requests where creator_id='10000000-0000-4000-8000-000000000001'),
   'paid', null, null)$$,
 'P0001', 'A successful manual transfer reference is required before marking a payout paid',
 'admin cannot mark payout paid without transfer reference'
);
select lives_ok(
 $$select public.admin_transition_creator_payout(
   (select id from public.creator_payout_requests where creator_id='10000000-0000-4000-8000-000000000001'),
   'paid', 'TEST-UTR-0001', 'Synthetic test transfer only')$$,
 'admin can record completed manual transfer with reference'
);

select is(
 (select count(*) from public.creator_earning_entries
   where source_id = (select id from public.creator_payout_requests where creator_id='10000000-0000-4000-8000-000000000001')
     and earning_source = 'payout' and entry_kind = 'debit'),
 1::bigint,
 'completed payout creates exactly one debit ledger entry'
);
select is(
 (select sum(case when entry_kind='credit' then amount_minor else -amount_minor end)
    from public.creator_earning_entries
   where creator_id='10000000-0000-4000-8000-000000000001' and currency='INR' and balance_status='available'),
 3000::numeric,
 'payout debit leaves the correct remaining balance'
);
select is(
 (select processed_by from public.creator_payout_requests
   where creator_id='10000000-0000-4000-8000-000000000001'),
 '10000000-0000-4000-8000-000000000005'::uuid,
 'payout audit records the authenticated admin'
);
select throws_ok(
 $select public.admin_transition_creator_payout(
   (select id from public.creator_payout_requests where creator_id='10000000-0000-4000-8000-000000000001'),
   'processing', null, null)$,
 'P0001', 'This payout status transition is not allowed',
 'paid payout cannot be reopened'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated","app_metadata":{"role":"user"}}';
select throws_ok(
 $select public.issue_creator_platform_reward(
   '10000000-0000-4000-8000-000000000002', 500, 'INR', 'Test reward', '20000000-0000-4000-8000-000000000001')$,
 'P0001', 'Only active administrators can issue creator rewards',
 'ordinary creator cannot issue platform rewards'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000005","role":"authenticated","app_metadata":{"role":"moderator"}}';
select throws_ok(
 $select public.issue_creator_platform_reward(
   '10000000-0000-4000-8000-000000000002', 500, 'INR', 'Test reward', '20000000-0000-4000-8000-000000000001')$,
 'P0001', 'Only active administrators can issue creator rewards',
 'moderator cannot issue financial rewards'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000005","role":"authenticated","app_metadata":{"role":"admin"}}';
select lives_ok(
 $select public.issue_creator_platform_reward(
   '10000000-0000-4000-8000-000000000002', 500, 'INR', 'Test platform reward', '20000000-0000-4000-8000-000000000001')$,
 'admin can issue a platform-funded reward to a verified adult'
);
select lives_ok(
 $select public.issue_creator_platform_reward(
   '10000000-0000-4000-8000-000000000002', 500, 'INR', 'Test platform reward', '20000000-0000-4000-8000-000000000001')$,
 'repeating the same reward request is idempotent'
);
select is(
 (select count(*) from public.creator_earning_entries
   where idempotency_key='20000000-0000-4000-8000-000000000001'),
 1::bigint,
 'idempotent reward request creates exactly one ledger credit'
);
select throws_ok(
 $select public.issue_creator_platform_reward(
   '10000000-0000-4000-8000-000000000002', 600, 'INR', 'Changed amount', '20000000-0000-4000-8000-000000000001')$,
 'P0001', 'Idempotency key was already used for a different reward',
 'reward idempotency key cannot be reused for different amount'
);

set local "request.jwt.claims" = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated","app_metadata":{"role":"user"}}';
select throws_ok(
 $$update public.creator_payout_requests set status='paid'
   where creator_id='10000000-0000-4000-8000-000000000001'$$,
 '42501', 'permission denied for table creator_payout_requests',
 'creator cannot directly update payout status'
);

reset role;
select throws_ok(
 $$update public.creator_earning_entries set description='tampered'
   where creator_id='10000000-0000-4000-8000-000000000001'$$,
 'P0001', 'Creator earning ledger entries are immutable',
 'earning ledger entries cannot be edited'
);

select * from finish();
rollback;
