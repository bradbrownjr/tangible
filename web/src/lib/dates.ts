// The server sends every date in UTC. A date without a time ("2026-12-30") is
// stored as midnight UTC, so it must not be converted: in Maine it would show
// as the day before.
const PLAIN_DATE = /^(\d{4})-(\d{2})-(\d{2})T00:00(?::00(?:\.0+)?)?(?:Z|\+00:00)$/;

/** Read a server date. A plain date becomes local midnight of the same day. */
export function parseDate(iso: string): Date {
    const plain = PLAIN_DATE.exec(iso);
    return plain ? new Date(+plain[1], +plain[2] - 1, +plain[3]) : new Date(iso);
}

/** Value for `<input type="datetime-local">`, in local time. */
export function toLocalInput(value: string | Date | null | undefined): string {
    if (!value) return '';
    const date = typeof value === 'string' ? parseDate(value) : value;
    const pad = (n: number, width = 2) => String(n).padStart(width, '0');
    return (
        `${pad(date.getFullYear(), 4)}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
        `T${pad(date.getHours())}:${pad(date.getMinutes())}`
    );
}

/** Value for `<input type="date">`, in local time. */
export function toLocalDateInput(value: string | Date | null | undefined): string {
    return toLocalInput(value).slice(0, 10);
}

/** Turn a `datetime-local` value into what the server expects. */
export function fromLocalInput(value: string): string | null {
    if (!value) return null;
    // Midnight is how a plain date looks in the field, so send it back as one.
    if (value.slice(10) === 'T00:00') return `${value}:00Z`;
    return new Date(value).toISOString();
}

/** Whole days from today to a server date. 0 is today, negative is past. */
export function daysUntil(iso: string): number {
    const day = (d: Date) => Date.UTC(d.getFullYear(), d.getMonth(), d.getDate());
    return (day(parseDate(iso)) - day(new Date())) / 86400000;
}
