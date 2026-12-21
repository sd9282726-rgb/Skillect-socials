-- Follow-request status changes must go through the guarded RPCs.
-- Direct table updates can mark a request accepted without creating the follow row.
DROP POLICY IF EXISTS "Targets can update follow requests" ON public.follow_requests;

REVOKE UPDATE ON TABLE public.follow_requests FROM PUBLIC, anon, authenticated;

-- The request recipient responds through public.respond_private_connection(),
-- which validates ownership, pending state, and the explicit accept/decline choice.
