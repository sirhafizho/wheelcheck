-- V24: Security & Supabase RLS hardening
-- 1. Lock search_path on public.nearby_places_fallback (resolves mutable search_path lint)
ALTER FUNCTION public.nearby_places_fallback(DOUBLE PRECISION, DOUBLE PRECISION, INTEGER, INTEGER)
    SET search_path = public, pg_catalog;

-- 2. Harden Supabase PostgREST privileges and RLS policies when running on Supabase
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated')
       AND EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'auth') THEN

        -- Prevent authenticated/anon clients from updating role, is_verified, password_hash, or email via PostgREST
        REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON TABLE public.users FROM anon, authenticated;
        GRANT SELECT, UPDATE (name, updated_at) ON TABLE public.users TO authenticated;

        -- Only expose APPROVED places via public PostgREST reads
        DROP POLICY IF EXISTS places_public_read ON public.places;
        CREATE POLICY places_public_read ON public.places
            FOR SELECT TO public
            USING (status = 'APPROVED');

        -- Optimize RLS policies with (select auth.uid()) so Postgres evaluates once per query
        DROP POLICY IF EXISTS users_auth_select ON public.users;
        CREATE POLICY users_auth_select ON public.users
            FOR SELECT TO authenticated
            USING ((select auth.uid())::text = id::text);

        DROP POLICY IF EXISTS users_auth_update ON public.users;
        CREATE POLICY users_auth_update ON public.users
            FOR UPDATE TO authenticated
            USING ((select auth.uid())::text = id::text)
            WITH CHECK ((select auth.uid())::text = id::text);

        DROP POLICY IF EXISTS favorites_auth_select ON public.favorites;
        CREATE POLICY favorites_auth_select ON public.favorites
            FOR SELECT TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS favorites_auth_insert ON public.favorites;
        CREATE POLICY favorites_auth_insert ON public.favorites
            FOR INSERT TO authenticated
            WITH CHECK ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS favorites_auth_delete ON public.favorites;
        CREATE POLICY favorites_auth_delete ON public.favorites
            FOR DELETE TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS reviews_auth_insert ON public.accessibility_reviews;
        CREATE POLICY reviews_auth_insert ON public.accessibility_reviews
            FOR INSERT TO authenticated
            WITH CHECK ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS reviews_auth_update ON public.accessibility_reviews;
        CREATE POLICY reviews_auth_update ON public.accessibility_reviews
            FOR UPDATE TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS reviews_auth_delete ON public.accessibility_reviews;
        CREATE POLICY reviews_auth_delete ON public.accessibility_reviews
            FOR DELETE TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS comments_auth_insert ON public.comments;
        CREATE POLICY comments_auth_insert ON public.comments
            FOR INSERT TO authenticated
            WITH CHECK ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS comments_auth_update ON public.comments;
        CREATE POLICY comments_auth_update ON public.comments
            FOR UPDATE TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS comments_auth_delete ON public.comments;
        CREATE POLICY comments_auth_delete ON public.comments
            FOR DELETE TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS comment_votes_auth_insert ON public.comment_votes;
        CREATE POLICY comment_votes_auth_insert ON public.comment_votes
            FOR INSERT TO authenticated
            WITH CHECK ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS comment_votes_auth_delete ON public.comment_votes;
        CREATE POLICY comment_votes_auth_delete ON public.comment_votes
            FOR DELETE TO authenticated
            USING ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS photos_auth_insert ON public.photos;
        CREATE POLICY photos_auth_insert ON public.photos
            FOR INSERT TO authenticated
            WITH CHECK ((select auth.uid())::text = user_id::text);

        DROP POLICY IF EXISTS photos_auth_delete ON public.photos;
        CREATE POLICY photos_auth_delete ON public.photos
            FOR DELETE TO authenticated
            USING ((select auth.uid())::text = user_id::text);
    END IF;
END $$;
