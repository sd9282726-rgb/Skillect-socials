-- Enforce private-account visibility on profile content, not only profile headers.
DROP POLICY IF EXISTS "posts_select_approved" ON public.posts;
CREATE POLICY "posts_select_approved" ON public.posts
FOR SELECT TO authenticated, anon
USING (
  (moderation_status = 'approved' OR author_id = (select auth.uid()) OR public.is_admin_or_mod())
  AND NOT public.is_blocked_between((select auth.uid()), author_id)
  AND private.is_profile_public_or_self(author_id)
);

ALTER TABLE public.projects ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS projects_visible_by_profile_privacy ON public.projects;
CREATE POLICY projects_visible_by_profile_privacy ON public.projects
FOR SELECT TO authenticated, anon
USING (private.is_profile_public_or_self(owner_id));
DROP POLICY IF EXISTS projects_owner_manage ON public.projects;
CREATE POLICY projects_owner_manage ON public.projects
FOR ALL TO authenticated
USING (owner_id = (select auth.uid()))
WITH CHECK (owner_id = (select auth.uid()));

ALTER TABLE public.experiences ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS experiences_visible_by_profile_privacy ON public.experiences;
CREATE POLICY experiences_visible_by_profile_privacy ON public.experiences
FOR SELECT TO authenticated, anon
USING (private.is_profile_public_or_self(user_id));
DROP POLICY IF EXISTS experiences_owner_manage ON public.experiences;
CREATE POLICY experiences_owner_manage ON public.experiences
FOR ALL TO authenticated
USING (user_id = (select auth.uid()))
WITH CHECK (user_id = (select auth.uid()));

ALTER TABLE public.education ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS education_visible_by_profile_privacy ON public.education;
CREATE POLICY education_visible_by_profile_privacy ON public.education
FOR SELECT TO authenticated, anon
USING (private.is_profile_public_or_self(user_id));
DROP POLICY IF EXISTS education_owner_manage ON public.education;
CREATE POLICY education_owner_manage ON public.education
FOR ALL TO authenticated
USING (user_id = (select auth.uid()))
WITH CHECK (user_id = (select auth.uid()));

ALTER TABLE public.achievements ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS achievements_visible_by_profile_privacy ON public.achievements;
CREATE POLICY achievements_visible_by_profile_privacy ON public.achievements
FOR SELECT TO authenticated, anon
USING (private.is_profile_public_or_self(user_id));
DROP POLICY IF EXISTS achievements_owner_manage ON public.achievements;
CREATE POLICY achievements_owner_manage ON public.achievements
FOR ALL TO authenticated
USING (user_id = (select auth.uid()))
WITH CHECK (user_id = (select auth.uid()));
