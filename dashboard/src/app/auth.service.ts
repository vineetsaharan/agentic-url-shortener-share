import { Injectable, computed, signal } from '@angular/core';

const KEY = 'orchestrator.token';

/**
 * Holds the reviewer's access token for this browser tab only. It is kept in sessionStorage (gone when the tab closes),
 * never localStorage, and is sent only to the API. Storage can be blocked, so every access is guarded.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly current = signal<string | null>(read());

  readonly signedIn = computed(() => this.current() !== null);

  token(): string | null {
    return this.current();
  }

  signIn(token: string): void {
    const trimmed = token.trim();
    this.current.set(trimmed.length > 0 ? trimmed : null);
    write(this.current());
  }

  signOut(): void {
    this.current.set(null);
    write(null);
  }
}

function read(): string | null {
  try {
    return sessionStorage.getItem(KEY);
  } catch {
    return null;
  }
}

function write(token: string | null): void {
  try {
    if (token === null) {
      sessionStorage.removeItem(KEY);
    } else {
      sessionStorage.setItem(KEY, token);
    }
  } catch {
    // storage blocked: the token simply lives in memory for this page
  }
}
