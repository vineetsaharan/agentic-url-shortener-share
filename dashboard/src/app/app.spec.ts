import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import axe from 'axe-core';
import { App } from './app';
import { AuthService } from './auth.service';
import { waitFor } from './testing';

describe('App', () => {
  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
  });

  afterEach(() => sessionStorage.clear());

  it('asks for a reviewer token before showing anything else', async () => {
    const fixture = TestBed.createComponent(App);
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('app-sign-in'), 'the sign-in page');
    expect(root.textContent).toContain('Sign in as a reviewer');
    expect(root.querySelector('router-outlet')).toBeNull();
    expect(root.textContent).not.toContain('Sign out');
  });

  it('shows the app once signed in, and signs out again', async () => {
    TestBed.inject(AuthService).signIn('a-reviewer-token-123');
    const fixture = TestBed.createComponent(App);
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('router-outlet'), 'the app');
    expect(root.querySelector('app-sign-in')).toBeNull();

    Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.includes('Sign out'))!.click();
    await waitFor(fixture, () => root.querySelector('app-sign-in'), 'the sign-in page again');
  });

  it('has no detectable accessibility violations on the sign-in page', async () => {
    const fixture = TestBed.createComponent(App);
    const root = fixture.nativeElement as HTMLElement;
    document.body.appendChild(root);
    await waitFor(fixture, () => root.querySelector('app-sign-in'), 'the sign-in page');
    const results = await axe.run(root, { rules: { region: { enabled: false } } });
    root.remove();
    expect(results.violations.map((v) => v.id + ': ' + v.nodes.map((n) => n.html).join(' | '))).toEqual([]);
  });
});
