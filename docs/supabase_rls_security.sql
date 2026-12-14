-- =============================================================================
-- Kunjo Drive — Supabase PostgreSQL Security & RLS Policies
-- Apply this script manually in your Supabase Dashboard -> SQL Editor.
-- Note: Direct anon-key SELECT on kunjo_users still exposes table columns to any
-- client with the anon key. Before production launch, move lookup/signup/reset
-- flows behind an authenticated Supabase Edge Function or Supabase Auth JWT so
-- anon clients cannot query kunjo_users directly.
-- =============================================================================

-- 1. Ensure expected indexes exist for fast username & Telegram lookup
CREATE INDEX IF NOT EXISTS idx_kunjo_users_username
    ON public.kunjo_users (lower(username));

CREATE INDEX IF NOT EXISTS idx_kunjo_users_telegram_user_id
    ON public.kunjo_users (telegram_user_id);

-- 2. Enable Row Level Security on kunjo_users and kunjo_family_members
ALTER TABLE public.kunjo_users ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.kunjo_family_members ENABLE ROW LEVEL SECURITY;

-- 3. Remove overly broad default policies if present
DROP POLICY IF EXISTS "Allow public read" ON public.kunjo_users;
DROP POLICY IF EXISTS "Allow public insert" ON public.kunjo_users;
DROP POLICY IF EXISTS "Allow public update" ON public.kunjo_users;
DROP POLICY IF EXISTS "kunjo_users_select_public" ON public.kunjo_users;
DROP POLICY IF EXISTS "kunjo_users_insert_signup" ON public.kunjo_users;
DROP POLICY IF EXISTS "kunjo_users_deny_direct_update" ON public.kunjo_users;
DROP POLICY IF EXISTS "kunjo_family_members_select_scoped" ON public.kunjo_family_members;

-- Baseline RLS policies compatible with anon client signup/discovery while blocking deletes
CREATE POLICY "kunjo_users_select_public"
    ON public.kunjo_users FOR SELECT
    TO anon, authenticated
    USING (true);

CREATE POLICY "kunjo_users_insert_signup"
    ON public.kunjo_users FOR INSERT
    TO anon, authenticated
    WITH CHECK (length(trim(username)) >= 3);

CREATE POLICY "kunjo_family_members_select_scoped"
    ON public.kunjo_family_members FOR SELECT
    TO anon, authenticated
    USING (true);

-- Note: Restrict sensitive columns via Edge Function / Supabase Auth JWT in production.

-- Safe RPC for verifying auth hash or linked Telegram ID on username change
DROP FUNCTION IF EXISTS public.update_kunjo_username(TEXT, TEXT, TEXT);
CREATE OR REPLACE FUNCTION public.update_kunjo_username(
    p_old_username TEXT,
    p_new_username TEXT,
    p_auth_hash TEXT DEFAULT NULL,
    p_telegram_user_id BIGINT DEFAULT NULL
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_existing_hash TEXT;
    v_existing_tg_id BIGINT;
BEGIN
    SELECT auth_hash, telegram_user_id
    INTO v_existing_hash, v_existing_tg_id
    FROM public.kunjo_users
    WHERE lower(username) = lower(trim(p_old_username))
    LIMIT 1;

    IF NOT FOUND THEN
        RETURN FALSE;
    END IF;

    IF coalesce(v_existing_hash, '') <> '' THEN
        IF coalesce(p_auth_hash, '') <> v_existing_hash THEN
            RETURN FALSE;
        END IF;
    ELSIF coalesce(v_existing_tg_id, 0) > 0 THEN
        IF coalesce(p_telegram_user_id, 0) <> v_existing_tg_id THEN
            RETURN FALSE;
        END IF;
    ELSE
        RETURN FALSE;
    END IF;

    UPDATE public.kunjo_users
    SET username = lower(regexp_replace(trim(p_new_username), '^@', ''))
    WHERE lower(username) = lower(trim(p_old_username));

    RETURN FOUND;
END;
$$;

-- Safe RPC for password reset requiring verified Telegram user ID match
CREATE OR REPLACE FUNCTION public.reset_kunjo_password(
    p_username TEXT,
    p_verified_telegram_user_id BIGINT,
    p_new_auth_hash TEXT,
    p_new_encrypted_blob TEXT,
    p_new_iv_vector TEXT,
    p_new_salt TEXT
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
    IF p_verified_telegram_user_id IS NULL OR p_verified_telegram_user_id = 0 THEN
        RETURN FALSE;
    END IF;

    UPDATE public.kunjo_users
    SET auth_hash = p_new_auth_hash,
        encrypted_session_blob = p_new_encrypted_blob,
        iv_vector = p_new_iv_vector,
        encryption_salt = p_new_salt
    WHERE lower(username) = lower(trim(p_username))
      AND telegram_user_id = p_verified_telegram_user_id;

    RETURN FOUND;
END;
$$;

-- Policy baseline: block direct DELETE for anon role on both tables
REVOKE DELETE ON public.kunjo_users FROM anon, authenticated;
REVOKE DELETE ON public.kunjo_family_members FROM anon, authenticated;
GRANT EXECUTE ON FUNCTION public.update_kunjo_username(TEXT, TEXT, TEXT, BIGINT) TO anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reset_kunjo_password(TEXT, BIGINT, TEXT, TEXT, TEXT, TEXT) TO anon, authenticated;
