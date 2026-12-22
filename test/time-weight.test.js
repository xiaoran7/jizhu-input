import test from 'node:test';
import assert from 'node:assert/strict';
import { calculateTimeWeight } from '../src/time-weight.js';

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
