import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink, RouterOutlet } from '@angular/router';
import { AuthService } from './auth.service';
import { SignIn } from './sign-in';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, SignIn],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <a class="skip-link" href="#main">Skip to content</a>
    <header class="app-header">
      <a routerLink="/" class="brand">Agentic SDLC orchestrator</a>
      @if (auth.signedIn()) {
        <button type="button" (click)="auth.signOut()">Sign out</button>
      }
    </header>
    <main id="main" tabindex="-1">
      @if (auth.signedIn()) {
        <router-outlet />
      } @else {
        <app-sign-in />
      }
    </main>
  `,
})
export class App {
  protected readonly auth = inject(AuthService);
}
