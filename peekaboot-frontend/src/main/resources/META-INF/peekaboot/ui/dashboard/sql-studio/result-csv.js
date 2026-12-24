/** A run's columns and the rows it fetched as CSV (RFC 4180). NULL is left empty, and an empty text is quoted. */
export function resultCsv(columns, rows) {
    return [columns.map(({name}) => field(name)), ...rows.map(row => row.map(cell => (cell ? field(cellText(cell)) : '')))]
        .map(fields => fields.join(','))
        .join('\r\n');
}

function cellText({text, cut, binaryBytes}) {
    if (binaryBytes != null) return `binary (${binaryBytes} bytes)`;
    return cut ? `${text}…` : text;
}

function field(text) {
    return text === '' || /[",\r\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
}
