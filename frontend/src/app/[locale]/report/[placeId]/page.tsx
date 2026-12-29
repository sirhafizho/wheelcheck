'use client';

import { use, useEffect, useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { ReportWizard } from '@/components/report/ReportWizard';
import { usePlace } from '@/hooks/usePlaces';
import { api } from '@/lib/api';
import { LoadingSpinner } from '@/components/ui/LoadingSpinner';
import { Button } from '@/components/ui/Button';
import { createClient } from '@/lib/supabase/client';
import type { CreateReportRequest } from '@/lib/types';

type Params = Promise<{ locale: string; placeId: string }>;

interface ReportPageProps {
  params: Params;
}

export default function ReportPage({ params }: ReportPageProps) {
  const { locale, placeId } = use(params);
  const router = useRouter();
  const t = useTranslations();
  const { place, loading } = usePlace(placeId);
  const [submitted, setSubmitted] = useState(false);
  const [isLoggedIn, setIsLoggedIn] = useState<boolean | null>(null);
  const [submitError, setSubmitError] = useState<string | null>(null);

  useEffect(() => {
    const supabase = createClient();
    supabase.auth.getSession().then(({ data: { session } }) => {
      setIsLoggedIn(!!session?.access_token);
    }).catch(() => setIsLoggedIn(false));
  }, []);

  const handleSubmit = async (report: CreateReportRequest) => {
    setSubmitError(null);
    try {
      const supabase = createClient();
      const { data: { session } } = await supabase.auth.getSession();
      const token = session?.access_token;
      if (!token) {
        setSubmitError(t('report.loginRequiredSubmit'));
        return;
      }
      await api.createReport(report, token);
      setSubmitted(true);

      // Redirect after 2 seconds
      setTimeout(() => {
        router.push(`/${locale}/places/${placeId}`);
      }, 2000);
    } catch (error) {
      console.error('Failed to submit report:', error);
      setSubmitError(t('report.submitError'));
    }
  };

  const handleCancel = () => {
    router.back();
  };

  if (loading) {
    return (
      <div className="flex h-full items-center justify-center pb-16">
        <LoadingSpinner size="lg" />
      </div>
    );
  }

  if (!place) {
    return (
      <div className="h-full overflow-y-auto pb-16">
        <div className="max-w-4xl mx-auto px-4 py-8">
          <div className="bg-red-50 border border-red-200 rounded-lg p-4 text-red-700 mb-4">
            Place not found
          </div>
          <Button onClick={() => router.back()}>
            {t('common.back')}
          </Button>
        </div>
      </div>
    );
  }

  if (submitted) {
    return (
      <div className="h-full overflow-y-auto pb-16">
        <div className="max-w-4xl mx-auto px-4 py-12 text-center">
          <div className="bg-white rounded-lg shadow-lg p-8">
            <div className="text-6xl mb-4">🎉</div>
            <h1 className="text-2xl font-bold text-gray-900 mb-2">
              {t('report.thanks')}
            </h1>
            <p className="text-gray-600">
              {t('report.submitted')}
            </p>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="h-full overflow-y-auto pb-16">
      <div className="max-w-4xl mx-auto px-4 py-6">
        {isLoggedIn === false && (
          <div
            className="mb-4 flex flex-col sm:flex-row sm:items-center sm:justify-between gap-3 rounded-xl border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900"
            role="status"
          >
            <span>{t('report.loginRequiredNotice')}</span>
            <Link
              href={`/${locale}/profile`}
              className="inline-flex items-center justify-center rounded-lg bg-emerald-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-emerald-700 shrink-0"
            >
              {t('report.goToLogin')}
            </Link>
          </div>
        )}

        {submitError && (
          <div
            className="mb-4 flex flex-col sm:flex-row sm:items-center sm:justify-between gap-3 rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700"
            role="alert"
          >
            <span>{submitError}</span>
            <Link
              href={`/${locale}/profile`}
              className="inline-flex items-center justify-center rounded-lg bg-red-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-red-700 shrink-0"
            >
              {t('report.goToLogin')}
            </Link>
          </div>
        )}

        <ReportWizard
          placeId={placeId}
          placeName={place.name}
          onSubmit={handleSubmit}
          onCancel={handleCancel}
        />
      </div>
    </div>
  );
}
