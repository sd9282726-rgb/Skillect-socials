-- Unified durable in-app notifications + Firebase push delivery.
-- STAGED ONLY. Do not apply to production without explicit approval.
-- Required setup after migration:
--   1) Store a random high-entropy value in Supabase Vault as push_delivery_secret.
--   2) Set FIREBASE_SERVICE_ACCOUNT_JSON as an Edge Function secret.
--   3) Deploy send-push from this branch.
-- Notifications remain durable in public.notifications if FCM is unavailable.

CREATE SCHEMA IF NOT EXISTS extensions;
CREATE EXTENSION IF NOT EXISTS pg_net WITH SCHEMA extensions;
CREATE SCHEMA IF NOT EXISTS vault;
CREATE EXTENSION IF NOT EXISTS supabase_vault WITH SCHEMA vault;

-- Upgrade the original 0002 notification shape before newer functions and
-- indexes reference the unified user_id/message/read contract.
DO $compat$
DECLARE
  v_constraint record;
BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'recipient_id'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'user_id'
  ) THEN
    ALTER TABLE public.notifications RENAME COLUMN recipient_id TO user_id;
  END IF;

  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'is_read'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'read'
  ) THEN
    ALTER TABLE public.notifications RENAME COLUMN is_read TO read;
  END IF;

  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'title'
  ) AND NOT EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = 'public' AND table_name = 'notifications' AND column_name = 'message'
  ) THEN
    ALTER TABLE public.notifications RENAME COLUMN title TO message;
  END IF;

  FOR v_constraint IN
    SELECT conname
    FROM pg_constraint
    WHERE conrelid = 'public.notifications'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) ILIKE '%type%'
  LOOP
    EXECUTE format('ALTER TABLE public.notifications DROP CONSTRAINT %I', v_constraint.conname);
  END LOOP;
END;
$compat$;

ALTER TABLE public.notifications
  ADD COLUMN IF NOT EXISTS entity_type text,
  ADD COLUMN IF NOT EXISTS event_key text;

-- Reconcile legacy member counts now that pending requests are excluded.
UPDATE public.communities c
SET member_count = (
  SELECT count(*)::integer
  FROM public.community_members cm
  WHERE cm.community_id = c.id AND cm.status = 'active'
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_notifications_event_key
  ON public.notifications (event_key)
  WHERE event_key IS NOT NULL;

-- Per-user push preferences. Durable in-app notifications are always stored;
-- these flags control only whether the matching event is sent through FCM.
CREATE TABLE IF NOT EXISTS public.user_preferences (
  user_id uuid PRIMARY KEY REFERENCES public.profiles(id) ON DELETE CASCADE,
  notify_likes boolean NOT NULL DEFAULT true,
  notify_comments boolean NOT NULL DEFAULT true,
  notify_messages boolean NOT NULL DEFAULT true,
  notify_community_updates boolean NOT NULL DEFAULT true,
  updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.user_preferences
  ADD COLUMN IF NOT EXISTS notify_likes boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_comments boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_messages boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS notify_community_updates boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS updated_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE public.user_preferences ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.user_preferences FROM anon;
GRANT SELECT, INSERT, UPDATE ON public.user_preferences TO authenticated;
DROP POLICY IF EXISTS "user_preferences_owner" ON public.user_preferences;
CREATE POLICY "user_preferences_owner" ON public.user_preferences
  FOR ALL TO authenticated
  USING (auth.uid() = user_id)
  WITH CHECK (auth.uid() = user_id);

CREATE OR REPLACE FUNCTION public.upsert_my_notification_preferences(
  p_notify_likes boolean,
  p_notify_comments boolean,
  p_notify_messages boolean,
  p_notify_community_updates boolean
)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_user_id uuid := auth.uid();
BEGIN
  IF v_user_id IS NULL THEN
    RAISE EXCEPTION 'Authentication required';
  END IF;
  INSERT INTO public.user_preferences
    (user_id, notify_likes, notify_comments, notify_messages, notify_community_updates, updated_at)
  VALUES
    (v_user_id, p_notify_likes, p_notify_comments, p_notify_messages, p_notify_community_updates, now())
  ON CONFLICT (user_id) DO UPDATE SET
    notify_likes = EXCLUDED.notify_likes,
    notify_comments = EXCLUDED.notify_comments,
    notify_messages = EXCLUDED.notify_messages,
    notify_community_updates = EXCLUDED.notify_community_updates,
    updated_at = now();
END;
$$;
REVOKE ALL ON FUNCTION public.upsert_my_notification_preferences(boolean, boolean, boolean, boolean) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.upsert_my_notification_preferences(boolean, boolean, boolean, boolean) TO authenticated;

-- The Edge Function can retrieve the Vault secret only with service_role.
CREATE OR REPLACE FUNCTION public.get_push_delivery_secret()
RETURNS text
LANGUAGE sql
SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT decrypted_secret
  FROM vault.decrypted_secrets
  WHERE name = 'push_delivery_secret'
  LIMIT 1;
$$;

REVOKE ALL ON FUNCTION public.get_push_delivery_secret() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_push_delivery_secret() TO service_role;

-- One push attempt per durable notification. The notification row is committed
-- independently of FCM availability, so the in-app inbox remains authoritative.
CREATE OR REPLACE FUNCTION public.dispatch_notification_push()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  v_secret text;
BEGIN
  IF NEW.actor_id IS NOT NULL AND NEW.actor_id = NEW.user_id THEN
    RETURN NEW;
  END IF;

  SELECT decrypted_secret INTO v_secret
  FROM vault.decrypted_secrets
  WHERE name = 'push_delivery_secret'
  LIMIT 1;

  IF v_secret IS NULL OR v_secret = '' THEN
    RAISE WARNING 'push_delivery_secret is not configured; notification % remains in-app only', NEW.id;
    RETURN NEW;
  END IF;

  PERFORM net.http_post(
    url := 'https://chohswyxsckpwyzlbzav.supabase.co/functions/v1/send-push',
    body := jsonb_build_object(
      'notification_id', NEW.id,
      'user_id', NEW.user_id
    ),
    headers := jsonb_build_object(
      'Content-Type', 'application/json',
      'x-push-secret', v_secret
    ),
    timeout_milliseconds := 5000
  );
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_dispatch_notification_push ON public.notifications;
CREATE TRIGGER trg_dispatch_notification_push
AFTER INSERT ON public.notifications
FOR EACH ROW
EXECUTE FUNCTION public.dispatch_notification_push();

-- Standard post likes: durable inbox + push event with a post deep link.
CREATE OR REPLACE FUNCTION public.handle_post_like_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_author_id uuid;
BEGIN
  PERFORM set_config('app.internal_trigger', 'on', true);
  IF TG_OP = 'INSERT' THEN
    UPDATE public.posts SET likes_count = likes_count + 1
    WHERE id = NEW.post_id RETURNING author_id INTO v_author_id;
    IF v_author_id IS NOT NULL AND v_author_id <> NEW.user_id
       AND NOT EXISTS (SELECT 1 FROM public.blocks b WHERE (b.blocker_id = v_author_id AND b.blocked_id = NEW.user_id) OR (b.blocker_id = NEW.user_id AND b.blocked_id = v_author_id)) THEN
      INSERT INTO public.notifications
        (user_id, actor_id, type, entity_id, entity_type, message, event_key)
      VALUES
        (v_author_id, NEW.user_id, 'like', NEW.post_id, 'post',
         'Someone liked your Skillect post.',
         'post_like:' || NEW.post_id::text || ':' || NEW.user_id::text || ':' || txid_current()::text)
      ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
    END IF;
    RETURN NEW;
  ELSIF TG_OP = 'DELETE' THEN
    UPDATE public.posts SET likes_count = GREATEST(0, likes_count - 1) WHERE id = OLD.post_id;
    RETURN OLD;
  END IF;
  RETURN NULL;
END;
$$;

-- Comments and replies route to the post discussion.
CREATE OR REPLACE FUNCTION public.handle_post_comment_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_post_author uuid;
  v_parent_author uuid;
  v_parent_id uuid;
  v_type text;
BEGIN
  PERFORM set_config('app.internal_trigger', 'on', true);
  IF TG_OP = 'INSERT' THEN
    UPDATE public.posts SET comments_count = comments_count + 1
    WHERE id = NEW.post_id RETURNING author_id INTO v_post_author;
    IF v_post_author IS NOT NULL AND v_post_author <> NEW.author_id
       AND NOT EXISTS (SELECT 1 FROM public.blocks b WHERE (b.blocker_id = v_post_author AND b.blocked_id = NEW.author_id) OR (b.blocker_id = NEW.author_id AND b.blocked_id = v_post_author)) THEN
      v_parent_id := COALESCE(
        NULLIF(to_jsonb(NEW)->>'parent_id', '')::uuid,
        NULLIF(to_jsonb(NEW)->>'parent_comment_id', '')::uuid
      );
      v_type := CASE WHEN v_parent_id IS NOT NULL THEN 'reply' ELSE 'comment' END;
      INSERT INTO public.notifications
        (user_id, actor_id, type, entity_id, entity_type, message, event_key)
      VALUES
        (v_post_author, NEW.author_id, v_type, NEW.post_id, 'post',
          left(NEW.content, 120), 'post_comment:' || NEW.id::text || ':' || v_post_author::text)
      ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
    END IF;

    IF v_parent_id IS NOT NULL THEN
      IF to_regclass('public.comments') IS NOT NULL THEN
        EXECUTE 'SELECT author_id FROM public.comments WHERE id = $1'
          INTO v_parent_author USING v_parent_id;
      ELSIF to_regclass('public.post_comments') IS NOT NULL THEN
        EXECUTE 'SELECT author_id FROM public.post_comments WHERE id = $1'
          INTO v_parent_author USING v_parent_id;
      END IF;
      IF v_parent_author IS NOT NULL
         AND v_parent_author <> NEW.author_id
         AND v_parent_author IS DISTINCT FROM v_post_author
         AND NOT EXISTS (SELECT 1 FROM public.blocks b WHERE (b.blocker_id = v_parent_author AND b.blocked_id = NEW.author_id) OR (b.blocker_id = NEW.author_id AND b.blocked_id = v_parent_author)) THEN
        INSERT INTO public.notifications
          (user_id, actor_id, type, entity_id, entity_type, message, event_key)
        VALUES
          (v_parent_author, NEW.author_id, 'reply', NEW.post_id, 'post',
            left(NEW.content, 120),
           'comment_reply:' || NEW.id::text || ':' || v_parent_author::text)
        ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
      END IF;
    END IF;
    RETURN NEW;
  ELSIF TG_OP = 'DELETE' THEN
    UPDATE public.posts SET comments_count = GREATEST(0, comments_count - 1) WHERE id = OLD.post_id;
    RETURN OLD;
  END IF;
  RETURN NULL;
END;
$$;

-- New followers open the actor's profile.
CREATE OR REPLACE FUNCTION public.handle_follow_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  PERFORM set_config('app.internal_trigger', 'on', true);
  IF TG_OP = 'INSERT' THEN
    UPDATE public.profiles SET following_count = following_count + 1 WHERE id = NEW.follower_id;
    UPDATE public.profiles SET followers_count = followers_count + 1 WHERE id = NEW.following_id;
    IF NEW.follower_id <> NEW.following_id THEN
      INSERT INTO public.notifications
        (user_id, actor_id, type, entity_id, entity_type, message, event_key)
      VALUES
        (NEW.following_id, NEW.follower_id, 'follow', NEW.follower_id, 'profile',
          'Started following your Skillect profile.',
         'new_follow:' || NEW.follower_id::text || ':' || NEW.following_id::text || ':' || txid_current()::text)
      ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
    END IF;
    RETURN NEW;
  ELSIF TG_OP = 'DELETE' THEN
    UPDATE public.profiles SET following_count = GREATEST(0, following_count - 1) WHERE id = OLD.follower_id;
    UPDATE public.profiles SET followers_count = GREATEST(0, followers_count - 1) WHERE id = OLD.following_id;
    RETURN OLD;
  END IF;
  RETURN NULL;
END;
$$;

-- Direct messages open the correct conversation and respect blocks.
CREATE OR REPLACE FUNCTION public.handle_new_message_updates()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  UPDATE public.conversations SET updated_at = now() WHERE id = NEW.conversation_id;
  INSERT INTO public.notifications
    (user_id, actor_id, type, entity_id, entity_type, message, event_key)
  SELECT cp.user_id, NEW.sender_id, 'message', NEW.conversation_id, 'conversation',
          left(COALESCE(NULLIF(NEW.content, ''), 'Sent an attachment'), 120),
         'new_message:' || NEW.id::text || ':' || cp.user_id::text
  FROM public.conversation_participants cp
  WHERE cp.conversation_id = NEW.conversation_id
    AND cp.user_id <> NEW.sender_id
    AND NOT EXISTS (SELECT 1 FROM public.blocks b WHERE (b.blocker_id = cp.user_id AND b.blocked_id = NEW.sender_id) OR (b.blocker_id = NEW.sender_id AND b.blocked_id = cp.user_id))
  ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
  RETURN NEW;
END;
$$;

-- Pending memberships are not counted as members.
CREATE OR REPLACE FUNCTION public.handle_community_member_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NEW.status = 'active' THEN
      UPDATE public.communities SET member_count = member_count + 1 WHERE id = NEW.community_id;
    END IF;
    RETURN NEW;
  ELSIF TG_OP = 'DELETE' THEN
    IF OLD.status = 'active' THEN
      UPDATE public.communities SET member_count = GREATEST(0, member_count - 1) WHERE id = OLD.community_id;
    END IF;
    RETURN OLD;
  ELSIF TG_OP = 'UPDATE' THEN
    IF OLD.status <> 'active' AND NEW.status = 'active' THEN
      UPDATE public.communities SET member_count = member_count + 1 WHERE id = NEW.community_id;
    ELSIF OLD.status = 'active' AND NEW.status <> 'active' THEN
      UPDATE public.communities SET member_count = GREATEST(0, member_count - 1) WHERE id = NEW.community_id;
    END IF;
    RETURN NEW;
  END IF;
  RETURN NULL;
END;
$$;

DROP TRIGGER IF EXISTS trg_community_member_change ON public.community_members;
CREATE TRIGGER trg_community_member_change
AFTER INSERT OR UPDATE OR DELETE ON public.community_members
FOR EACH ROW
EXECUTE FUNCTION public.handle_community_member_change();

-- Private-community requests notify only the owner and active moderators.
CREATE OR REPLACE FUNCTION public.notify_community_join_request()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_name text;
BEGIN
  IF NEW.status <> 'pending' THEN RETURN NEW; END IF;
  SELECT name INTO v_name FROM public.communities WHERE id = NEW.community_id;
  INSERT INTO public.notifications
    (user_id, actor_id, type, entity_id, entity_type, message, event_key)
  SELECT recipients.user_id, NEW.user_id, 'community', NEW.community_id, 'community',
          'A member requested to join ' || COALESCE(v_name, 'your community') || '.',
         'community_join_request:' || NEW.community_id::text || ':' || NEW.user_id::text || ':' || recipients.user_id::text || ':' || NEW.created_at::text
  FROM (
    SELECT c.created_by AS user_id
    FROM public.communities c WHERE c.id = NEW.community_id
    UNION
    SELECT cm.user_id
    FROM public.community_members cm
    WHERE cm.community_id = NEW.community_id
      AND cm.status = 'active'
      AND cm.role IN ('owner', 'moderator')
  ) recipients
  WHERE recipients.user_id <> NEW.user_id
    AND NOT EXISTS (SELECT 1 FROM public.blocks b WHERE (b.blocker_id = recipients.user_id AND b.blocked_id = NEW.user_id) OR (b.blocker_id = NEW.user_id AND b.blocked_id = recipients.user_id))
  ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_community_join_request_notifications ON public.community_members;
CREATE TRIGGER trg_community_join_request_notifications
AFTER INSERT ON public.community_members
FOR EACH ROW
WHEN (NEW.status = 'pending')
EXECUTE FUNCTION public.notify_community_join_request();

-- Requesters receive an in-app + push update after approval.
CREATE OR REPLACE FUNCTION public.notify_community_join_approval()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_actor uuid := auth.uid();
  v_name text;
BEGIN
  IF OLD.status = 'pending' AND NEW.status = 'active' THEN
    SELECT name INTO v_name FROM public.communities WHERE id = NEW.community_id;
    INSERT INTO public.notifications
      (user_id, actor_id, type, entity_id, entity_type, message, event_key)
    VALUES
      (NEW.user_id, v_actor, 'community', NEW.community_id, 'community',
        'Your request to join ' || COALESCE(v_name, 'the community') || ' was approved.',
       'community_join_approved:' || NEW.community_id::text || ':' || NEW.user_id::text || ':' || COALESCE(NEW.created_at::text, now()::text))
    ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_community_join_approval_notifications ON public.community_members;
CREATE TRIGGER trg_community_join_approval_notifications
AFTER UPDATE OF status ON public.community_members
FOR EACH ROW
WHEN (OLD.status = 'pending' AND NEW.status = 'active')
EXECUTE FUNCTION public.notify_community_join_approval();

-- A removed pending request is a rejection only when someone other than the
-- requester removed it; cancelling one's own request does not create a notice.
CREATE OR REPLACE FUNCTION public.notify_community_join_rejection()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_actor uuid := auth.uid();
  v_name text;
BEGIN
  IF OLD.status = 'pending' AND (v_actor IS NULL OR v_actor <> OLD.user_id) THEN
    SELECT name INTO v_name FROM public.communities WHERE id = OLD.community_id;
    INSERT INTO public.notifications
      (user_id, actor_id, type, entity_id, entity_type, message, event_key)
    VALUES
      (OLD.user_id, v_actor, 'community', OLD.community_id, 'community',
        'Your request to join ' || COALESCE(v_name, 'the community') || ' was declined.',
       'community_join_rejected:' || OLD.community_id::text || ':' || OLD.user_id::text || ':' || OLD.created_at::text)
    ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
  END IF;
  RETURN OLD;
END;
$$;

DROP TRIGGER IF EXISTS trg_community_join_rejection_notifications ON public.community_members;
CREATE TRIGGER trg_community_join_rejection_notifications
AFTER DELETE ON public.community_members
FOR EACH ROW
WHEN (OLD.status = 'pending')
EXECUTE FUNCTION public.notify_community_join_rejection();

-- New approved community posts notify active members only. This includes
-- private communities, where membership RLS ensures no non-member is targeted.
CREATE OR REPLACE FUNCTION public.notify_community_post()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_author_name text;
BEGIN
  IF NEW.community_id IS NULL OR NEW.moderation_status <> 'approved' THEN
    RETURN NEW;
  END IF;
  IF TG_OP = 'UPDATE' AND OLD.moderation_status = 'approved' THEN
    RETURN NEW;
  END IF;
  SELECT display_name INTO v_author_name FROM public.profiles WHERE id = NEW.author_id;
  INSERT INTO public.notifications
    (user_id, actor_id, type, entity_id, entity_type, message, event_key)
  SELECT cm.user_id, NEW.author_id, 'community', NEW.community_id, 'community',
          COALESCE(NULLIF(v_author_name, ''), 'A member') || ' posted in your community.',
         'community_post:' || NEW.id::text || ':' || cm.user_id::text
  FROM public.community_members cm
  WHERE cm.community_id = NEW.community_id
    AND cm.status = 'active'
    AND cm.user_id <> NEW.author_id
    AND NOT EXISTS (SELECT 1 FROM public.blocks b WHERE (b.blocker_id = cm.user_id AND b.blocked_id = NEW.author_id) OR (b.blocker_id = NEW.author_id AND b.blocked_id = cm.user_id))
  ON CONFLICT (event_key) WHERE event_key IS NOT NULL DO NOTHING;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_community_post_notifications ON public.posts;
CREATE TRIGGER trg_community_post_notifications
AFTER INSERT OR UPDATE ON public.posts
FOR EACH ROW
EXECUTE FUNCTION public.notify_community_post();

CREATE INDEX IF NOT EXISTS idx_notifications_recipient_unread_created
  ON public.notifications (user_id, read, created_at DESC);
