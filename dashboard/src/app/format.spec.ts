import { formatDuration, formatPercent, nodeStyle, runStyle } from './format';

describe('formatDuration', () => {
  it('reads ISO-8601 durations', () => {
    expect(formatDuration('PT1M5.3S')).toBe('1m 5s');
    expect(formatDuration('PT2H')).toBe('2h');
    expect(formatDuration('PT0.25S')).toBe('250ms');
    expect(formatDuration('PT0S')).toBe('0s');
    expect(formatDuration('P1DT2H')).toBe('1d 2h');
  });

  it('shows a dash for missing or unreadable values', () => {
    expect(formatDuration(null)).toBe('–');
    expect(formatDuration(undefined)).toBe('–');
    expect(formatDuration('')).toBe('–');
    expect(formatDuration('soon')).toBe('–');
  });
});

describe('state styles', () => {
  it('formats a fraction as a percentage', () => {
    expect(formatPercent(0.5)).toBe('50%');
    expect(formatPercent(1)).toBe('100%');
  });

  it('gives every state a word and a symbol, not only a colour', () => {
    for (const state of ['PENDING', 'READY', 'RUNNING', 'AWAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'RETRYING', 'ROLLED_BACK', 'STALE', 'SKIPPED', 'CANCELLED'] as const) {
      const style = nodeStyle(state);
      expect(style.label.length).toBeGreaterThan(0);
      expect(style.symbol.length).toBeGreaterThan(0);
    }
    for (const state of ['RUNNING', 'SUCCEEDED', 'FAILED', 'STOPPED', 'ERROR'] as const) {
      expect(runStyle(state).label.length).toBeGreaterThan(0);
    }
  });

  it('does not fail on a state it has not heard of', () => {
    expect(nodeStyle('NEW_STATE' as never).label).toBe('NEW_STATE');
  });
});
