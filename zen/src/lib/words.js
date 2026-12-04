/** Dates in words, as the phone says them (Ago in Ui.kt): "just now", "today, 3:06 PM", "3 days ago". */

const DAY = 86400000;

function midnight(t) { const d = new Date(t); d.setHours(0, 0, 0, 0); return d.getTime(); }

export function ago(at, now = Date.now()) {
  const ms = now - at;
  if (ms >= 0 && ms < 60000) return 'just now';
  if (ms >= 0 && ms < 3600000) { const m = Math.floor(ms / 60000); return m === 1 ? '1 minute ago' : m + ' minutes ago'; }
  const days = ms < 0 ? -1 : Math.round((midnight(now) - midnight(at)) / DAY);
  const time = () => new Date(at).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
  if (days === 0) return 'today, ' + time();
  if (days === 1) return 'yesterday, ' + time();
  if (days >= 2 && days <= 6) return days + ' days ago';
  const d = new Date(at);
  if (d.getFullYear() === new Date(now).getFullYear()) return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
  return d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
}
