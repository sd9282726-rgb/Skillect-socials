-- Restrict client read-cursor writes to the timestamp only.
-- Some supported bootstrap schemas do not include conversation_reads because
-- the live project created it in a separately applied historical migration.
-- Keep local migration replay portable without changing the live schema.

DO $$
BEGIN
  IF to_regclass('public.conversation_reads') IS NOT NULL THEN
    REVOKE UPDATE ON TABLE public.conversation_reads FROM PUBLIC, anon, authenticated;
    REVOKE UPDATE (conversation_id, user_id, last_read_at)
      ON TABLE public.conversation_reads FROM PUBLIC, anon, authenticated;
    GRANT UPDATE (last_read_at)
      ON TABLE public.conversation_reads TO authenticated;
  END IF;
END
$$;
