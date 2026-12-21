CREATE OR REPLACE FUNCTION public.upsert_my_message_privacy(p_message_privacy text)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_user_id uuid := auth.uid();
BEGIN
  IF v_user_id IS NULL THEN RAISE EXCEPTION 'Authentication required' USING errcode='42501'; END IF;
  IF p_message_privacy IS NULL OR p_message_privacy NOT IN ('everyone','mutual_connections','nobody') THEN
    RAISE EXCEPTION 'Invalid message privacy option';
  END IF;
  INSERT INTO public.user_preferences(user_id,message_privacy,allow_message_requests,updated_at)
  VALUES(v_user_id,p_message_privacy,p_message_privacy <> 'nobody',now())
  ON CONFLICT(user_id) DO UPDATE SET
    message_privacy=EXCLUDED.message_privacy,
    allow_message_requests=EXCLUDED.allow_message_requests,
    updated_at=now();
END;
$$;
REVOKE ALL ON FUNCTION public.upsert_my_message_privacy(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.upsert_my_message_privacy(text) TO authenticated;
