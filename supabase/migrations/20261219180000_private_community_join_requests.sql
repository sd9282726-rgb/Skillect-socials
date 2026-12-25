-- Private community membership requests.
-- Requests use community_members.status='pending'; only active rows count as members.

ALTER TABLE public.community_members
  ADD COLUMN IF NOT EXISTS status text NOT NULL DEFAULT 'active'
  CHECK (status IN ('active', 'pending'));

CREATE OR REPLACE FUNCTION private.can_manage_community(target_community_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT
    EXISTS (
      SELECT 1
      FROM public.communities c
      WHERE c.id = target_community_id
        AND c.created_by = (SELECT auth.uid())
    )
    OR EXISTS (
      SELECT 1
      FROM public.community_members cm
      WHERE cm.community_id = target_community_id
        AND cm.user_id = (SELECT auth.uid())
        AND cm.status = 'active'
        AND cm.role IN ('owner', 'moderator')
    );
$$;

REVOKE ALL ON FUNCTION private.can_manage_community(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION private.can_manage_community(uuid) TO authenticated;

DROP POLICY IF EXISTS "Users join communities" ON public.community_members;
CREATE POLICY "Users join public communities or request private access"
ON public.community_members
FOR INSERT
TO authenticated
WITH CHECK (
  user_id = (SELECT auth.uid())
  AND private.is_profile_onboarded()
  AND (
    (
      role = 'member'
      AND status = 'active'
      AND EXISTS (
        SELECT 1 FROM public.communities c
        WHERE c.id = community_members.community_id
          AND c.is_private = false
      )
    )
    OR
    (
      role = 'member'
      AND status = 'pending'
      AND EXISTS (
        SELECT 1 FROM public.communities c
        WHERE c.id = community_members.community_id
          AND c.is_private = true
      )
    )
    OR
    (
      role = 'owner'
      AND status = 'active'
      AND EXISTS (
        SELECT 1 FROM public.communities c
        WHERE c.id = community_members.community_id
          AND c.created_by = (SELECT auth.uid())
      )
    )
  )
);

-- Signed-in users can discover private community metadata and request access.
-- Private community members and posts remain protected by their own RLS policies.
DROP POLICY IF EXISTS "Public communities readable" ON public.communities;
CREATE POLICY "Community directory readable"
ON public.communities
FOR SELECT
TO anon, authenticated
USING (
  is_private = false
  OR (SELECT auth.uid()) IS NOT NULL
  OR created_by = (SELECT auth.uid())
  OR private.is_active_community_member(id)
);

CREATE POLICY "Users can view their own community membership"
ON public.community_members
FOR SELECT
TO authenticated
USING (user_id = (SELECT auth.uid()));

CREATE POLICY "Community managers approve pending join requests"
ON public.community_members
FOR UPDATE
TO authenticated
USING (
  status = 'pending'
  AND role = 'member'
  AND private.can_manage_community(community_id)
)
WITH CHECK (
  status = 'active'
  AND role = 'member'
  AND private.can_manage_community(community_id)
);

CREATE OR REPLACE FUNCTION private.guard_community_join_request_approval()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $guard$
BEGIN
  IF OLD.status <> 'pending'
     OR OLD.role <> 'member'
     OR NEW.status <> 'active'
     OR NEW.role <> OLD.role
     OR NEW.user_id <> OLD.user_id
     OR NEW.community_id <> OLD.community_id
     OR NOT private.can_manage_community(OLD.community_id) THEN
    RAISE EXCEPTION 'Only a community owner or moderator can approve a pending join request.';
  END IF;
  RETURN NEW;
END;
$guard$;

REVOKE ALL ON FUNCTION private.guard_community_join_request_approval() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION private.guard_community_join_request_approval() TO authenticated;

CREATE TRIGGER guard_community_join_request_approval
BEFORE UPDATE ON public.community_members
FOR EACH ROW
WHEN (OLD.status = 'pending')
EXECUTE FUNCTION private.guard_community_join_request_approval();

CREATE POLICY "Community managers reject pending join requests"
ON public.community_members
FOR DELETE
TO authenticated
USING (
  status = 'pending'
  AND role = 'member'
  AND private.can_manage_community(community_id)
);

COMMENT ON FUNCTION private.can_manage_community(uuid)
IS 'Returns true when the current authenticated user owns or actively moderates the target community.';
