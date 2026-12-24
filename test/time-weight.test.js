import test from 'node:test';
import assert from 'node:assert/strict';
import { calculateTimeWeight, parseTimestamp } from '../src/time-weight.js';

test('time weight is one for a current sample', () => {
  assert.equal(calculateTimeWeight({ sampleAtMs: 1000, asOfMs: 1000, halfLifeDays: 45 }), 1);
});

test('time weight is one half after one half life', () => {
  const halfLife = 45 * 86_400_000;
  const weight = calculateTimeWeight({ sampleAtMs: 1000, asOfMs: 1000 + halfLife, halfLifeDays: 45 });
  assert.ok(Math.abs(weight - 0.5) < 0.0000001);
});

test('future sample does not receive more than current weight', () => {
  const weight = calculateTimeWeight({ sampleAtMs: 2000, asOfMs: 1000, halfLifeDays: 45 });
  assert.equal(weight, 1);
});

test('parseTimestamp accepts numeric millisecond boundaries and ISO 8601 strings', () => {
  assert.equal(parseTimestamp(0, 'from'), 0);
  assert.equal(parseTimestamp(-1000, 'from'), -1000);
  assert.equal(parseTimestamp(1796889600000, 'from'), 1796889600000);
  assert.equal(parseTimestamp(8_640_000_000_000_000, 'to'), 8_640_000_000_000_000);
  assert.equal(parseTimestamp(-8_640_000_000_000_000, 'from'), -8_640_000_000_000_000);
  assert.equal(parseTimestamp('2026-12-10T00:00:00.000Z', 'from'), Date.parse('2026-12-10T00:00:00.000Z'));
  assert.equal(parseTimestamp('2026-01-01', 'from'), Date.parse('2026-01-01'));
});

test('parseTimestamp rejects invalid strings, non-safe integers, floats, NaN, and Infinity', () => {
  for (const invalid of [
    'not-a-date',
    '1e12',
    '123.45',
    '',
    NaN,
    Infinity,
    -Infinity,
    123.45,
    Number.MAX_SAFE_INTEGER + 1,
    8_640_000_000_000_001,
    -8_640_000_000_000_001,
    null,
    undefined
  ]) {
    assert.throws(() => parseTimestamp(invalid, 'from'), TypeError);
  }
});
