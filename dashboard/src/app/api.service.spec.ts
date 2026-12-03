import { HttpClient, HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ApiService, authInterceptor, describeError } from './api.service';
import { AuthService } from './auth.service';

describe('ApiService and the auth interceptor', () => {
  let api: ApiService;
  let auth: AuthService;
  let http: HttpTestingController;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withInterceptors([authInterceptor])), provideHttpClientTesting()],
    });
    api = TestBed.inject(ApiService);
    auth = TestBed.inject(AuthService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
  });

  it('sends the reviewer token on API calls', () => {
    auth.signIn('  secret-token-value  ');
    api.runs().subscribe();
    const request = http.expectOne('/api/runs');
    expect(request.request.headers.get('Authorization')).toBe('Bearer secret-token-value');
    request.flush([]);
  });

  it('sends nothing before sign-in, and never to other addresses', () => {
    api.runs().subscribe();
    expect(http.expectOne('/api/runs').request.headers.has('Authorization')).toBeFalse();
    auth.signIn('secret-token-value');
    TestBed.inject(HttpClient).get('https://elsewhere.example/data').subscribe();
    expect(http.expectOne('https://elsewhere.example/data').request.headers.has('Authorization')).toBeFalse();
  });

  it('signs out when the API refuses the token', () => {
    auth.signIn('expired-token-value');
    expect(auth.signedIn()).toBeTrue();
    api.runs().subscribe({ error: () => undefined });
    http.expectOne('/api/runs').flush({ detail: 'nope' }, { status: 401, statusText: 'Unauthorized' });
    expect(auth.signedIn()).toBeFalse();
  });

  it('keeps the token in session storage only', () => {
    auth.signIn('secret-token-value');
    expect(sessionStorage.getItem('orchestrator.token')).toBe('secret-token-value');
    expect(localStorage.getItem('orchestrator.token')).toBeNull();
    auth.signOut();
    expect(sessionStorage.getItem('orchestrator.token')).toBeNull();
  });

  it('files decisions, answers and stops against the right addresses', () => {
    auth.signIn('secret-token-value');
    api.decide('run 1', 'design', 'approve', 'ok').subscribe();
    const decision = http.expectOne('/api/runs/run%201/approvals/design');
    expect(decision.request.body).toEqual({ decision: 'approve', comment: 'ok' });
    decision.flush(null, { status: 204, statusText: 'No Content' });

    api.answer('r', 'clarify', { a: 'b' }).subscribe();
    expect(http.expectOne('/api/runs/r/questions/clarify').request.body).toEqual({ answers: { a: 'b' } });

    api.stop('r', 'because').subscribe();
    expect(http.expectOne('/api/runs/r/stop').request.body).toEqual({ reason: 'because' });
  });

  it('asks only for newer audit entries', () => {
    auth.signIn('secret-token-value');
    api.events('r', 41).subscribe();
    expect(http.expectOne((r) => r.url === '/api/runs/r/events' && r.params.get('after') === '41')).toBeTruthy();
  });

  it('explains errors in the API own words', () => {
    expect(describeError(new HttpErrorResponse({ status: 409, error: { detail: 'Nothing is waiting.' } }))).toBe('Nothing is waiting.');
    expect(describeError(new HttpErrorResponse({ status: 0 }))).toContain('cannot be reached');
    expect(describeError(new HttpErrorResponse({ status: 500, error: 'boom' }))).toBe('The request failed (500).');
    expect(describeError(new Error('x'))).toBe('Something went wrong.');
  });
});
