export function calculateTimeWeight({ sampleAtMs, asOfMs, halfLifeDays }) {
  if (!Number.isFinite(sampleAtMs) || !Number.isFinite(asOfMs)) {
    throw new TypeError('sampleAtMs and asOfMs must be finite numbers');
  }
  if (!Number.isFinite(halfLifeDays) || halfLifeDays <= 0) {
    throw new RangeError('halfLifeDays must be greater than zero');
  }

  const ageDays = Math.max(0, (asOfMs - sampleAtMs) / 86_400_000);
  return Math.exp((-Math.log(2) * ageDays) / halfLifeDays);
}

export function parseTimestamp(value, fieldName) {
  const milliseconds = typeof value === 'string' ? Date.parse(value) : value;
  if (!Number.isSafeInteger(milliseconds) || Math.abs(milliseconds) > 8_640_000_000_000_000) {
    throw new TypeError(`${fieldName} must be an ISO timestamp or milliseconds`);
  }
  return milliseconds;
}
