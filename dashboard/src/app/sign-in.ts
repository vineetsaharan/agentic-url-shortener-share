import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiService, describeError } from './api.service';
import { AuthService } from './auth.service';

/** Reviewers identify themselves with the access token they were given; the API works out who they are from it. */
@Component({
  selector: 'app-sign-in',
  imports: [FormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="card narrow" aria-labelledby="sign-in-title">
      <h2 id="sign-in-title">Sign in as a reviewer</h2>
      <p class="muted">
        Approvals and answers are recorded under your name. Enter the access token that was issued to you. It is kept only
        for this browser tab.
      </p>
      <form (ngSubmit)="submit()">
        <label for="token">Access token</label>
        <input id="token" name="token" type="password" autocomplete="off" required [(ngModel)]="token" />
        @if (error()) {
          <p class="error" role="alert">{{ error() }}</p>
        }
        <div class="actions">
          <button type="submit" class="primary" [disabled]="busy() || token.trim().length === 0">Sign in</button>
        </div>
      </form>
    </section>
  `,
})
export class SignIn {
  private readonly auth = inject(AuthService);
  private readonly api = inject(ApiService);

  protected token = '';
  protected readonly busy = signal(false);
  protected readonly error = signal('');

  protected submit(): void {
    this.busy.set(true);
    this.error.set('');
    this.auth.signIn(this.token);
    this.api.runs().subscribe({
      next: () => this.busy.set(false),
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(this.auth.signedIn() ? describeError(e) : 'That token was not accepted.');
      },
    });
  }
}
