import { NodeStateName, RunState } from './models';

/** Turns an ISO-8601 duration such as PT1M5.3S into "1m 5s". Null or unreadable values show as a dash. */
export function formatDuration(iso: string | null | undefined): string {
  if (!iso) {
    return '–';
  }
  const match = /^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$/.exec(iso);
  if (!match) {
    return '–';
  }
  const [, days, hours, minutes, seconds] = match;
  const parts: string[] = [];
  if (days) parts.push(`${days}d`);
  if (hours) parts.push(`${hours}h`);
  if (minutes) parts.push(`${minutes}m`);
  if (seconds) {
    const value = Number(seconds);
    if (parts.length === 0 && value < 1) {
      return value === 0 ? '0s' : `${Math.round(value * 1000)}ms`;
    }
    parts.push(`${Math.round(value)}s`);
  }
  return parts.length > 0 ? parts.join(' ') : '0s';
}

export function formatPercent(fraction: number): string {
  return `${Math.round(fraction * 100)}%`;
}

export interface StateStyle {
  label: string;
  symbol: string;
  css: string;
}

/** Every state has a word and a symbol as well as a colour, so nothing depends on seeing colour. */
const NODE_STATES: Record<NodeStateName, StateStyle> = {
  PENDING: { label: 'Pending', symbol: '·', css: 'idle' },
  READY: { label: 'Ready', symbol: '○', css: 'idle' },
  RUNNING: { label: 'Running', symbol: '▶', css: 'active' },
  AWAITING_APPROVAL: { label: 'Needs approval', symbol: '⏸', css: 'waiting' },
  SUCCEEDED: { label: 'Done', symbol: '✓', css: 'good' },
  FAILED: { label: 'Failed', symbol: '✕', css: 'bad' },
  RETRYING: { label: 'Retrying', symbol: '↻', css: 'active' },
  ROLLED_BACK: { label: 'Rolled back', symbol: '↶', css: 'bad' },
  STALE: { label: 'Out of date', symbol: '!', css: 'waiting' },
  SKIPPED: { label: 'Skipped', symbol: '⤼', css: 'idle' },
  CANCELLED: { label: 'Cancelled', symbol: '⊘', css: 'idle' },
};

export function nodeStyle(state: NodeStateName): StateStyle {
  return NODE_STATES[state] ?? { label: state, symbol: '?', css: 'idle' };
}

const RUN_STATES: Record<RunState, StateStyle> = {
  RUNNING: { label: 'Running', symbol: '▶', css: 'active' },
  SUCCEEDED: { label: 'Succeeded', symbol: '✓', css: 'good' },
  FAILED: { label: 'Failed', symbol: '✕', css: 'bad' },
  STOPPED: { label: 'Safe-stopped', symbol: '■', css: 'bad' },
  ERROR: { label: 'Error', symbol: '✕', css: 'bad' },
};

export function runStyle(state: RunState): StateStyle {
  return RUN_STATES[state] ?? { label: state, symbol: '?', css: 'idle' };
}
