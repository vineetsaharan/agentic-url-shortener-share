import { HttpClient, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { catchError, throwError } from 'rxjs';
import { AuthService } from './auth.service';
import { AuditEntry, Metrics, RunDetail, RunSummary, Scenario } from './models';

/** Adds the reviewer's token to API calls, and signs out when the API says it is no longer valid. */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const auth = inject(AuthService);
  const token = auth.token();
  if (!request.url.startsWith('/api/') || token === null) {
    return next(request);
  }
  return next(request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse && error.status === 401) {
        auth.signOut();
      }
      return throwError(() => error);
    }),
  );
};

/** The sentence to show for a failed call: the API's own explanation when it gave one. */
export function describeError(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const detail = (error.error as { detail?: unknown } | null)?.detail;
    if (typeof detail === 'string' && detail.length > 0) {
      return detail;
    }
    if (error.status === 0) {
      return 'The orchestrator API cannot be reached.';
    }
    return `The request failed (${error.status}).`;
  }
  return 'Something went wrong.';
}

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);

  runs() {
    return this.http.get<RunSummary[]>('/api/runs');
  }

  metrics() {
    return this.http.get<Metrics>('/api/metrics');
  }

  start(scenario: Scenario, request?: string) {
    return this.http.post<RunSummary>('/api/runs', request ? { scenario, request } : { scenario });
  }

  run(id: string) {
    return this.http.get<RunDetail>(`/api/runs/${encodeURIComponent(id)}`);
  }

  events(id: string, after: number) {
    return this.http.get<AuditEntry[]>(`/api/runs/${encodeURIComponent(id)}/events`, { params: { after } });
  }

  decide(id: string, nodeId: string, decision: 'approve' | 'reject', comment: string) {
    return this.http.post<void>(`/api/runs/${encodeURIComponent(id)}/approvals/${encodeURIComponent(nodeId)}`, {
      decision,
      comment,
    });
  }

  answer(id: string, nodeId: string, answers: Record<string, string>) {
    return this.http.post<void>(`/api/runs/${encodeURIComponent(id)}/questions/${encodeURIComponent(nodeId)}`, {
      answers,
    });
  }

  stop(id: string, reason: string) {
    return this.http.post<void>(`/api/runs/${encodeURIComponent(id)}/stop`, { reason });
  }

  report(id: string) {
    return this.http.get(`/api/runs/${encodeURIComponent(id)}/report`, { responseType: 'text' });
  }
}
