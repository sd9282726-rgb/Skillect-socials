// Fail-closed text moderation gateway for Skillect.
// Uses the same Sightengine credentials as the image moderation function.
// Requests must be authenticated with a signed-in Supabase user JWT.
const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json", "Cache-Control": "no-store" } });

async function rest(base: string, key: string, path: string, method = "GET", body?: unknown) {
  const response = await fetch(base + "/rest/v1/" + path, {
    method,
    headers: {
      apikey: key,
      Authorization: "Bearer " + key,
      "Content-Type": "application/json",
      Prefer: method === "POST" ? "return=representation" : "return=minimal",
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  if (!response.ok) throw new Error("Database request failed: " + response.status + " " + text.slice(0, 200));
  return text ? JSON.parse(text) : null;
}


function is16To17(value: unknown): boolean {
  if (typeof value !== "string") return false;
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return false;
  const year = Number(match[1]), month = Number(match[2]), day = Number(match[3]);
  const birth = new Date(Date.UTC(year, month - 1, day));
  if (birth.getUTCFullYear() !== year || birth.getUTCMonth() !== month - 1 || birth.getUTCDate() !== day) return false;
  const now = new Date();
  let age = now.getUTCFullYear() - year;
  if (now.getUTCMonth() < month - 1 || (now.getUTCMonth() === month - 1 && now.getUTCDate() < day)) age--;
  return age >= 16 && age <= 17;
}

function isAtLeast16(value: unknown): boolean {
  if (typeof value !== "string") return false;
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return false;
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const birth = new Date(Date.UTC(year, month - 1, day));
  if (birth.getUTCFullYear() !== year || birth.getUTCMonth() !== month - 1 || birth.getUTCDate() !== day) return false;
  const now = new Date();
  let age = now.getUTCFullYear() - year;
  if (now.getUTCMonth() < month - 1 || (now.getUTCMonth() === month - 1 && now.getUTCDate() < day)) age--;
  return age >= 16 && birth.getTime() <= now.getTime();
}

function ruleMatches(scan: Record<string, any>): string[] {
  const flagged: string[] = [];
  const keys = ["profanity", "personal", "link", "drug", "weapon", "spam", "content-trade", "money-transaction", "extremism", "violence", "self-harm", "medical"];
  for (const key of keys) {
    const entries = scan[key]?.matches;
    if (Array.isArray(entries) && entries.length > 0) {
      const unsafeLinks = key === "link" && entries.every((item: any) => item.category !== "unsafe");
      if (!unsafeLinks) flagged.push(key);
    }
  }
  return flagged;
}

function classify(scan: Record<string, any>): string[] {
  const classes = scan.moderation_classes || {};
  const flagged: string[] = [];
  if (Number(classes.sexual ?? 0) >= 0.15) flagged.push("sexual");
  if (Number(classes.discriminatory ?? 0) >= 0.55) flagged.push("discriminatory");
  if (Number(classes.insulting ?? 0) >= 0.75) flagged.push("insulting");
  if (Number(classes.violent ?? 0) >= 0.55) flagged.push("violent");
  if (Number(classes.toxic ?? 0) >= 0.70) flagged.push("toxic");
  if (Number(classes["self-harm"] ?? 0) >= 0.35) flagged.push("self-harm");
  return [...new Set([...flagged, ...ruleMatches(scan)])];
}

async function scanText(form: FormData): Promise<Record<string, any>> {
  const endpoint = "https://api.sightengine.com/1.0/text/check.json";
  let response: Response;
  try {
    response = await fetch(endpoint, { method: "POST", body: form });
  } catch (error) {
    console.warn("Sightengine connection failed; retrying once", String(error));
    await new Promise((resolve) => setTimeout(resolve, 150));
    response = await fetch(endpoint, { method: "POST", body: form });
  }
  if (response.status === 429 || response.status >= 500) {
    console.warn("Sightengine temporary response; retrying once", response.status);
    await new Promise((resolve) => setTimeout(resolve, 150));
    response = await fetch(endpoint, { method: "POST", body: form });
  }
  if (!response.ok) throw new Error("Sightengine returned HTTP " + response.status);
  return await response.json();
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const apiUser = Deno.env.get("SIGHTENGINE_API_USER");
  const apiSecret = Deno.env.get("SIGHTENGINE_API_SECRET");
  if (!base || !anon || !service) {
    return json(503, { error: "Skillect safety screening is not configured. Text publishing is paused." });
  }

  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Sign in to publish" });
  let userResponse: Response;
  try {
    userResponse = await fetch(base + "/auth/v1/user", {
      headers: { apikey: anon, Authorization: authorization },
    });
  } catch (error) {
    console.error("Auth verification request failed", error);
    return json(503, { error: "Sign-in verification is temporarily unavailable. Please retry." });
  }
  if (!userResponse.ok) return json(401, { error: "Invalid session" });
  const user = await userResponse.json();
  const userId = user?.id as string | undefined;
  if (!userId) return json(401, { error: "Invalid session" });

  let input: Record<string, any>;
  try { input = await request.json(); } catch { return json(400, { error: "Invalid JSON" }); }
  const type = String(input.type || "");
  const rawContent = String(input.content || "").trim();
  const postTags = type === "post" && Array.isArray(input.tags)
    ? input.tags.map((item: unknown) => String(item).trim().replace(/^#/, "").slice(0, 30)).filter(Boolean).slice(0, 10)
    : [];
  const postCategory = type === "post" ? String(input.category || "").trim().slice(0, 64) : "";
  const profileFields = type === "profile"
    ? [
        String(input.display_name || ""),
        String(input.username || ""),
        String(input.bio || ""),
        String(input.location || ""),
        String(input.website || ""),
        ...(Array.isArray(input.skills) ? input.skills.map(String) : []),
        ...(Array.isArray(input.interests) ? input.interests.map(String) : []),
      ]
    : [];
  const projectFields = type === "project"
    ? [String(input.title || ""), String(input.description || ""), String(input.link || "")]
    : [];
  const postFields = type === "post" ? [rawContent, postCategory, ...postTags] : [];
  const communityFields = type === "community" ? [String(input.name || ""), String(input.description || "")] : [];
  const moderationText = (type === "profile" ? profileFields.join("\n") : type === "project" ? projectFields.join("\n") : type === "post" ? postFields.join("\n") : type === "community" ? communityFields.join("\n") : rawContent).trim();
  const content = rawContent || moderationText;
  if (!["post", "comment", "message", "message_request", "profile", "media_caption", "project", "community"].includes(type)) return json(400, { error: "Unsupported content type" });

  if (type === "profile" && input.onboarded === true) {
    try {
      const profiles = await rest(base, service, "profiles?select=onboarded,date_of_birth&id=eq." + encodeURIComponent(userId) + "&limit=1");
      const existing = Array.isArray(profiles) ? profiles[0] : null;
      const dob = Object.prototype.hasOwnProperty.call(input, "date_of_birth")
        ? input.date_of_birth
        : existing?.date_of_birth;
      if (!isAtLeast16(dob)) {
        return json(403, { error: "Skillect is available worldwide to people aged 16 and above." });
      }
    } catch {
      return json(503, { error: "Could not verify your 16+ profile. Nothing was saved." });
    }
  }

  const maxLength = type === "post" || type === "media_caption" ? 5000 : type === "comment" ? 1500 : type === "profile" ? 5000 : type === "project" ? 2500 : type === "community" ? 400 : 2000;
  if (!moderationText || moderationText.length > maxLength) return json(400, { error: "Text is empty or exceeds the allowed length" });

  // Profile eligibility and account restrictions are independent checks.
  // Run them together so they do not add two sequential database round-trips.
  let profileRows: any = null;
  let restrictions: any = null;
  try {
    const profileTask = type === "profile"
      ? Promise.resolve(null)
      : rest(base, service, "profiles?select=onboarded,date_of_birth&id=eq." + encodeURIComponent(userId) + "&limit=1");
    [profileRows, restrictions] = await Promise.all([
      profileTask,
      rest(base, service, "account_enforcements?select=status&user_id=eq." + encodeURIComponent(userId) + "&limit=1"),
    ]);
  } catch (error) {
    console.error("Account eligibility verification failed", { type, error: String(error) });
    return json(503, { error: "Could not verify account status. Please retry." });
  }
  if (type !== "profile") {
    const profile = Array.isArray(profileRows) ? profileRows[0] : null;
    if (!profile?.onboarded || !isAtLeast16(profile.date_of_birth)) {
      return json(403, { error: "Complete your profile and verify that you are 16 or older before messaging." });
    }
  }
  if (Array.isArray(restrictions) && restrictions.length > 0) {
    return json(403, { error: "This account is restricted" });
  }

  if (type !== "profile" && (!apiUser || !apiSecret) && type !== "media_caption") return json(503, { error: "Text publishing moderation is not configured. Nothing was published." });
  if (type === "media_caption" && (!apiUser || !apiSecret)) {
    return json(200, { status: "pending_review", message: "Caption will be reviewed with the uploaded media." });
  }

  if (type === "profile") {
    const displayName = String(input.display_name || "").trim().slice(0, 80);
    const username = String(input.username || "").trim().replace(/^@+/, "").toLowerCase().slice(0, 30);
    if (!displayName || !username) return json(400, { error: "Display name and username are required." });
    if (!/^[a-z0-9_.]{3,30}$/.test(username)) return json(400, { error: "Username must be 3–30 characters and use letters, numbers, dots or underscores." });
    const record: Record<string, unknown> = {
      id: userId,
      display_name: displayName,
      username,
      bio: String(input.bio || "").trim().slice(0, 500),
      skills: Array.isArray(input.skills) ? input.skills.map((item: unknown) => String(item).trim().slice(0, 40)).filter(Boolean).slice(0, 60) : [],
      interests: Array.isArray(input.interests) ? input.interests.map((item: unknown) => String(item).trim().slice(0, 40)).filter(Boolean).slice(0, 60) : [],
      onboarded: true,
    };
    if (Object.prototype.hasOwnProperty.call(input, "location")) record.location = String(input.location || "").trim().slice(0, 100);
    if (Object.prototype.hasOwnProperty.call(input, "country")) record.country = String(input.country || "").trim().slice(0, 100);
    if (Object.prototype.hasOwnProperty.call(input, "date_of_birth")) record.date_of_birth = String(input.date_of_birth || "");
    if (Object.prototype.hasOwnProperty.call(input, "is_private")) {
      if (typeof input.is_private !== "boolean") return json(400, { error: "is_private must be a boolean" });
      record.is_private = input.is_private;
    }
    if (Object.prototype.hasOwnProperty.call(input, "website")) {
      const website = String(input.website || "").trim().slice(0, 500);
      if (website) {
        try {
          const parsed = new URL(website);
          if (!["http:", "https:"].includes(parsed.protocol) || !parsed.hostname.includes(".")) {
            return json(400, { error: "Enter a valid website URL" });
          }
        } catch {
          return json(400, { error: "Enter a valid website URL" });
        }
      }
      record.website = website;
    }
    if (Object.prototype.hasOwnProperty.call(input, "avatar_url")) {
      const avatar = String(input.avatar_url || "").trim();
      const validPreset = ["avatar-1", "avatar-2", "avatar-3", "avatar-4", "avatar-5", "avatar-6"].includes(avatar);
      const validPhoto = avatar.toLowerCase().startsWith("https://") && avatar.length <= 500;
      if (!validPreset && !validPhoto) return json(400, { error: "Choose an available Skillect avatar or a secure profile photo URL." });
      record.avatar_url = avatar;
    }
    if (Object.prototype.hasOwnProperty.call(input, "cover_url")) {
      const cover = input.cover_url == null ? "" : String(input.cover_url).trim();
      if (cover && (!cover.toLowerCase().startsWith("https://") || cover.length > 500)) {
        return json(400, { error: "Choose a secure HTTPS profile background URL." });
      }
      record.cover_url = cover;
    }
    try {
      const response = await fetch(base + "/rest/v1/profiles?on_conflict=id&select=id,onboarded,display_name,username", {
        method: "POST",
        headers: { apikey: service, Authorization: "Bearer " + service, "Content-Type": "application/json", Prefer: "resolution=merge-duplicates,return=representation" },
        body: JSON.stringify(record),
      });
      if (!response.ok) {
        const details = await response.text();
        console.error("Profile upsert failed", response.status, details.slice(0, 300));
        if (response.status === 409) return json(409, { error: "That username is already taken. Choose another one." });
        return json(503, { error: "Your profile could not be saved. Please try again." });
      }
      const saved = await response.json();
      if (!Array.isArray(saved) || saved.length !== 1 || saved[0]?.id !== userId || saved[0]?.onboarded !== true) return json(503, { error: "Profile save could not be confirmed." });
      return json(200, { status: "approved", profile_saved: true });
    } catch (error) {
      console.error("Profile save error", error);
      return json(503, { error: "Your profile could not be saved. Please try again." });
    }
  }

  const communityId = type === "post" && input.community_id ? String(input.community_id) : null;
  if (communityId) {
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(communityId)) {
      return json(400, { error: "Invalid community" });
    }
    try {
      const communities = await rest(base, service, "communities?select=id&id=eq." + encodeURIComponent(communityId) + "&limit=1");
      if (!Array.isArray(communities) || communities.length === 0) return json(404, { error: "Community not found" });
      const memberships = await rest(base, service, "community_members?select=id&community_id=eq." + encodeURIComponent(communityId) + "&user_id=eq." + encodeURIComponent(userId) + "&status=eq.active&limit=1");
      if (!Array.isArray(memberships) || memberships.length === 0) return json(403, { error: "Join this community before posting" });
    } catch {
      return json(503, { error: "Could not verify community membership" });
    }
  }

  const form = new FormData();
  form.append("text", moderationText);
  form.append("lang", "en");
  form.append("mode", "rules,ml");
  form.append("models", "general,self-harm");
  form.append("categories", "profanity,personal,link,drug,weapon,spam,content-trade,money-transaction,extremism,violence,self-harm,medical");
  form.append("opt_countries", "in");
  form.append("api_user", apiUser);
  form.append("api_secret", apiSecret);

  // Start the external scan while conversation membership, block and minor-safety
  // checks run. The message is still never saved until both checks approve it.
  const preflightScanPromise = type === "comment" || type === "message"
    ? scanText(form)
        .then((scan) => ({ scan, error: null as unknown }))
        .catch((error: unknown) => ({ scan: null, error }))
    : null;

  if (type === "comment" || type === "message") {
    const parentId = String(type === "comment" ? input.post_id || "" : input.conversation_id || "");
    if (!parentId) return json(400, { error: type === "comment" ? "post_id is required" : "conversation_id is required" });
    if (type === "comment") {
      try {
        const posts = await rest(base, service, "posts?select=id,moderation_hidden&id=eq." + encodeURIComponent(parentId) + "&limit=1");
        if (!Array.isArray(posts) || posts.length === 0 || posts[0].moderation_hidden) return json(404, { error: "Post not found" });
      } catch { return json(503, { error: "Could not verify the post" }); }
    } else {
      try {
        const participants = await rest(base, service, "conversation_participants?select=user_id&conversation_id=eq." + encodeURIComponent(parentId));
        if (!Array.isArray(participants) || !participants.some((p: any) => p.user_id === userId)) return json(403, { error: "You are not a participant in this conversation" });
        const others = participants.map((p: any) => p.user_id).filter((id: string) => id !== userId);
        if (others.length) {
          // Verify block, age and minor-network rules concurrently. These checks
          // remain mandatory, but serial REST calls were adding seconds to every send.
          const [blocks, profiles, preferences] = await Promise.all([
            rest(base, service, "blocks?select=id&or=(" + others.map((other: string) => "and(blocker_id.eq." + userId + ",blocked_id.eq." + other + "),and(blocker_id.eq." + other + ",blocked_id.eq." + userId + ")").join(",") + ")&limit=1"),
            rest(base, service, "profiles?select=id,date_of_birth&id=in.(" + others.join(",") + ")"),
            rest(base, service, "user_preferences?select=user_id,message_privacy,allow_message_requests&user_id=in.(" + others.join(",") + ")"),
          ]);
          if (Array.isArray(blocks) && blocks.length) return json(403, { error: "Messaging is unavailable because one account has blocked the other" });
          if (!Array.isArray(profiles) || profiles.length !== others.length) return json(503, { error: "Could not verify messaging safety settings" });
          const privacyByUser = new Map((Array.isArray(preferences) ? preferences : []).map((p: any) => [p.user_id, p]));
          for (const otherId of others) {
            const pref = privacyByUser.get(otherId) || {};
            const privacy = String(pref.message_privacy || (pref.allow_message_requests === false ? "nobody" : "everyone"));
            if (privacy === "nobody" || pref.allow_message_requests === false) {
              return json(403, { error: "This person is not accepting messages" });
            }
            if (privacy === "mutual_connections" || privacy === "following") {
              const [recipientFollowsSender, senderFollowsRecipient] = await Promise.all([
                rest(base, service, "follows?select=id&follower_id=eq." + otherId + "&following_id=eq." + userId + "&limit=1"),
                rest(base, service, "follows?select=id&follower_id=eq." + userId + "&following_id=eq." + otherId + "&limit=1"),
              ]);
              if (!Array.isArray(recipientFollowsSender) || !recipientFollowsSender.length ||
                  !Array.isArray(senderFollowsRecipient) || !senderFollowsRecipient.length) {
                return json(403, { error: "This person only accepts messages from mutual connections" });
              }
            }
            const recipientProfile = profiles.find((p: any) => p.id === otherId);
            if (recipientProfile && is16To17(recipientProfile.date_of_birth)) {
              const [recipientFollowsSender, senderFollowsRecipient] = await Promise.all([
                rest(base, service, "follows?select=id&follower_id=eq." + otherId + "&following_id=eq." + userId + "&limit=1"),
                rest(base, service, "follows?select=id&follower_id=eq." + userId + "&following_id=eq." + otherId + "&limit=1"),
              ]);
              if (!Array.isArray(recipientFollowsSender) || !recipientFollowsSender.length ||
                  !Array.isArray(senderFollowsRecipient) || !senderFollowsRecipient.length) {
                return json(403, { error: "This 16–17 account only accepts messages from mutual connections" });
              }
            }
          }
        }
      } catch (error) {
        console.error("Conversation permission verification failed", { conversationId: parentId, error: String(error) });
        return json(503, { error: "Could not verify conversation permissions. Please retry." });
      }
    }
  }

  let scan: Record<string, any>;
  try {
    if (preflightScanPromise) {
      const scanResult = await preflightScanPromise;
      if (scanResult.error) throw scanResult.error;
      scan = scanResult.scan ?? {};
    } else {
      scan = await scanText(form);
    }
  } catch (error) {
    console.error("Text safety screening failed", { type, error: String(error) });
    if (type === "media_caption") return json(200, { status: "pending_review", message: "Caption will be reviewed with the uploaded media." });
    return json(503, { error: "Text safety screening is temporarily unavailable. Your message was not sent. Please retry." });
  }
  if (scan.status !== "success" || !scan.moderation_classes) {
    if (type === "media_caption") return json(200, { status: "pending_review", message: "Caption will be reviewed with the uploaded media." });
    return json(503, { error: "Text safety screening returned no valid decision. Nothing was published." });
  }

  const flags = classify(scan);
  if (flags.length > 0) {
    try {
      await rest(base, service, "moderation_text_cases", "POST", {
        user_id: userId,
        content_type: type,
        content_snapshot: moderationText,
        reason: flags.join(","),
        provider_reference: scan?.request?.id ?? null,
        status: "blocked",
      });
    } catch {
      return json(503, { error: "The flagged text could not be safely recorded. Nothing was published." });
    }
    return json(422, { error: "This text did not pass Skillect's safety check.", categories: flags });
  }

  if (type === "media_caption" || type === "message_request") return json(200, { status: "approved" });

  let record: Record<string, any>;
  if (type === "profile") {
    record = {};
    if (Object.prototype.hasOwnProperty.call(input, "display_name")) record.display_name = String(input.display_name || "").trim().slice(0, 80);
    if (Object.prototype.hasOwnProperty.call(input, "username")) record.username = String(input.username || "").trim().slice(0, 30);
    if (Object.prototype.hasOwnProperty.call(input, "bio")) record.bio = String(input.bio || "").trim().slice(0, 300);
    if (Object.prototype.hasOwnProperty.call(input, "location")) record.location = String(input.location || "").trim().slice(0, 100);
    if (Object.prototype.hasOwnProperty.call(input, "website")) record.website = String(input.website || "").trim().slice(0, 500);
    if (Object.prototype.hasOwnProperty.call(input, "skills")) record.skills = Array.isArray(input.skills) ? input.skills.map((item: unknown) => String(item).trim().slice(0, 40)).filter(Boolean).slice(0, 20) : [];
    if (Object.prototype.hasOwnProperty.call(input, "interests")) record.interests = Array.isArray(input.interests) ? input.interests.map((item: unknown) => String(item).trim().slice(0, 40)).filter(Boolean).slice(0, 20) : [];
    // Country is stored as the selected country name (not a two-letter code); the current schema has no onboarding_completed_at or user_skills table, so onboarded + profiles.skills are canonical.
    if (Object.prototype.hasOwnProperty.call(input, "country")) record.country = String(input.country || "").trim().slice(0, 100);
    if (Object.prototype.hasOwnProperty.call(input, "avatar_url")) {
      const avatar = String(input.avatar_url || "");
      const isPresetAvatar = ["avatar-1", "avatar-2", "avatar-3", "avatar-4", "avatar-5", "avatar-6"].includes(avatar);
      const isSecurePhoto = avatar.toLowerCase().startsWith("https://") && avatar.length <= 500;
      if (!isPresetAvatar && !isSecurePhoto) return json(400, { error: "Choose one of the available Skillect avatars or a secure profile photo URL" });
      record.avatar_url = avatar;
    }
    if (Object.prototype.hasOwnProperty.call(input, "is_private")) record.is_private = Boolean(input.is_private);
    if (Object.prototype.hasOwnProperty.call(input, "onboarded")) record.onboarded = Boolean(input.onboarded);
    if (Object.prototype.hasOwnProperty.call(input, "date_of_birth")) record.date_of_birth = String(input.date_of_birth || "");
  } else if (type === "community") {
    const name = String(input.name || "").trim().slice(0, 60);
    const description = String(input.description || "").trim().slice(0, 240);
    const category = String(input.category || "general").trim().slice(0, 64);
    const avatar = String(input.avatar_url || "avatar-1");
    if (!name) return json(400, { error: "Community name is required" });
    if (!["avatar-1", "avatar-2", "avatar-3", "avatar-4", "avatar-5", "avatar-6"].includes(avatar)) return json(400, { error: "Choose one of the available Skillect community avatars" });
    record = { name, description, category, avatar_url: avatar, created_by: userId };
  } else if (type === "project") {
    const title = String(input.title || "").trim().slice(0, 100);
    const description = String(input.description || "").trim().slice(0, 2000);
    const link = String(input.link || "").trim().slice(0, 500);
    const status = String(input.status || "in_progress");
    if (!title) return json(400, { error: "Project title is required" });
    if (link && !/^https?:\/\//i.test(link)) return json(400, { error: "Project links must use http or https" });
    if (!["in_progress", "completed", "on_hold"].includes(status)) return json(400, { error: "Invalid project status" });
    record = { author_id: userId, title, description, link: link || null, status };
  } else if (type === "post") {
    const imageUrl = input.image_url ? String(input.image_url) : null;
    if (imageUrl) {
      try {
        const assets = await rest(base, service, "media_assets?select=id&owner_id=eq." + encodeURIComponent(userId) + "&public_url=eq." + encodeURIComponent(imageUrl) + "&status=eq.approved&limit=1");
        if (!Array.isArray(assets) || assets.length === 0) return json(403, { error: "Image has not passed media screening" });
      } catch { return json(503, { error: "Could not verify image approval" }); }
    }
    const mediaUrls = Array.isArray(input.media_urls)
      ? input.media_urls.map((item: unknown) => String(item).trim()).filter(Boolean).slice(0, 10)
      : imageUrl ? [imageUrl] : [];
    const mediaTypes = Array.isArray(input.media_types)
      ? input.media_types.map((item: unknown) => String(item).trim().toLowerCase()).filter(Boolean).slice(0, 10)
      : mediaUrls.map((url: string) => {
          const path = url.split("?")[0].toLowerCase();
          return [".mp4", ".mov", ".m4v", ".webm"].some((extension) => path.endsWith(extension)) ? "video" : "image";
        });
    const listField = (value: unknown, max = 20) =>
      Array.isArray(value) ? value.map((item: unknown) => String(item).trim()).filter(Boolean).slice(0, max) : [];
    record = {
      author_id: userId,
      content,
      tags: postTags,
      image_url: imageUrl,
      post_type: String(input.post_type || (mediaTypes.includes("video") ? "video" : imageUrl ? "image" : "text")).trim().toLowerCase(),
      media_urls: mediaUrls,
      media_types: mediaTypes,
      hashtags: listField(input.hashtags, 20),
      mentions: listField(input.mentions, 20),
      skill_tags: listField(input.skill_tags, 20),
    };
    if (postCategory) record.category = postCategory;
    if (communityId) record.community_id = communityId;
    for (const field of ["link_url", "link_title", "project_id", "reposted_post_id", "quoted_post_id"]) {
      if (typeof input[field] === "string" && input[field].trim()) record[field] = input[field].trim();
    }
  } else if (type === "comment") {
    record = { post_id: String(input.post_id), author_id: userId, content };
    if (input.parent_id) record.parent_id = String(input.parent_id);
  } else {
    record = { conversation_id: String(input.conversation_id), sender_id: userId, content };
  }

  try {
    if (type === "profile") {
      // Save with an id-based upsert so an account with a missing profile row
      // is repaired instead of silently reporting success after a zero-row update.
      const response = await fetch(base + "/rest/v1/profiles?on_conflict=id&select=id,onboarded,display_name,username", {
        method: "POST",
        headers: {
          apikey: service,
          Authorization: "Bearer " + service,
          "Content-Type": "application/json",
          Prefer: "resolution=merge-duplicates,return=representation",
        },
        body: JSON.stringify({ id: userId, ...record }),
      });
      if (!response.ok) throw new Error("Profile save failed: " + response.status);
      const saved = await response.json();
      if (!Array.isArray(saved) || saved.length !== 1 || saved[0]?.id !== userId || saved[0]?.onboarded !== true) {
        throw new Error("Profile save could not be confirmed");
      }
      return json(200, { status: "approved", profile_saved: true });
    }
    if (type === "project") {
      const projectId = input.project_id ? String(input.project_id) : null;
      if (projectId) {
        if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(projectId)) return json(400, { error: "Invalid project" });
        const owned = await rest(base, service, "projects?select=id&id=eq." + encodeURIComponent(projectId) + "&author_id=eq." + encodeURIComponent(userId) + "&limit=1");
        if (!Array.isArray(owned) || owned.length === 0) return json(404, { error: "Project not found" });
        await rest(base, service, "projects?id=eq." + encodeURIComponent(projectId) + "&author_id=eq." + encodeURIComponent(userId), "PATCH", record);
        return json(200, { status: "approved", id: projectId });
      }
      const createdProject = await rest(base, service, "projects?select=id", "POST", record);
      return json(200, { status: "approved", id: Array.isArray(createdProject) ? createdProject[0]?.id : null });
    }
    const table = type === "post" ? "posts" : type === "comment" ? "comments" : type === "community" ? "communities" : "messages";
    if (type === "comment") {
      const created = await rest(base, service, "comments?select=*,author:profiles(id,username,display_name,avatar_url)", "POST", record);
      const saved = Array.isArray(created) ? created[0] : null;
      if (!saved?.id) throw new Error("Comment could not be saved.");
      return json(200, {
        status: "approved",
        id: saved.id,
        comment_id: saved.id,
        post_id: saved.post_id,
        author_id: saved.author_id,
        parent_id: saved.parent_id ?? null,
        content: saved.content,
        moderation_status: saved.moderation_status ?? "approved",
        created_at: saved.created_at,
        author: saved.author ?? null,
      });
    }
    if (type === "message") {
      const created = await rest(base, service, "messages?select=id,conversation_id,sender_id,content,created_at", "POST", record);
      const saved = Array.isArray(created) ? created[0] : null;
      if (!saved?.id) return json(503, { error: "Message could not be saved." });
      return json(200, {
        status: "approved",
        id: saved.id,
        message_id: saved.id,
        conversation_id: saved.conversation_id,
        sender_id: saved.sender_id,
        content: saved.content,
        created_at: saved.created_at,
      });
    }
    const created = await rest(base, service, table + "?select=id", "POST", record);
    return json(200, { status: "approved", id: Array.isArray(created) ? created[0]?.id : null });
  } catch (error) {
    console.error("Moderated content save failed", { type, error: String(error) });
    return json(503, { error: type === "message" ? "Your message passed safety screening but could not be saved. Please retry." : "The content passed screening but could not be saved. Nothing was published." });
  }
});
