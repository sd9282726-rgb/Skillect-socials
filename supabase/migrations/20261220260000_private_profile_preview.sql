-- Safe profile preview allows a member to discover a private account and request access
-- without exposing the private profile row, biography, skills, or personal fields.
CREATE OR REPLACE FUNCTION public.get_private_profile_preview(p_profile_id uuid)
RETURNS TABLE (
  id uuid,
  username text,
  display_name text,
  avatar_url text,
  cover_url text,
  is_private boolean,
  account_status text,
  onboarded boolean
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT p.id,p.username,p.display_name,p.avatar_url,p.cover_url,p.is_private,p.account_status,p.onboarded
  FROM public.profiles p
  WHERE p.id=p_profile_id
    AND p.is_private=true
    AND p.account_status='active'
    AND auth.uid() IS NOT NULL
    AND p.id <> auth.uid()
    AND NOT private.accounts_are_blocked(auth.uid(),p.id)
    AND NOT EXISTS (
      SELECT 1 FROM public.follows f
      WHERE f.follower_id=auth.uid() AND f.following_id=p.id
    );
$$;
REVOKE ALL ON FUNCTION public.get_private_profile_preview(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.get_private_profile_preview(uuid) TO authenticated;
