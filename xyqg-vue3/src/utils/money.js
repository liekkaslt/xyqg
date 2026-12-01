// Voucher API amounts are integer cents.
export const formatCents = (value) =>
  Number.isFinite(Number(value)) ? (Number(value) / 100).toFixed(2) : '0.00'
