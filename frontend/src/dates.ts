/** Turns a datetime-local value (the visitor's own time zone) into the UTC instant the API expects. */
export const toIso = (local: string) => (local ? new Date(local).toISOString() : undefined)
