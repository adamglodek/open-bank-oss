// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

const TIMEOUT_MS = 8000

/** Runs one statement over ClickHouse's HTTP interface. Throws when it does not answer with rows. */
export async function clickhouseRows(sql: string): Promise<Record<string, unknown>[]> {
  const headers: Record<string, string> = { 'Content-Type': 'text/plain' }
  if (process.env.CLICKHOUSE_USER) headers['X-ClickHouse-User'] = process.env.CLICKHOUSE_USER
  if (process.env.CLICKHOUSE_PASSWORD) headers['X-ClickHouse-Key'] = process.env.CLICKHOUSE_PASSWORD

  const url = process.env.CLICKHOUSE_URL || 'http://localhost:8123'
  const res = await fetch(`${url}/?default_format=JSON`, {
    method: 'POST',
    headers,
    body: sql,
    cache: 'no-store',
    signal: AbortSignal.timeout(TIMEOUT_MS),
  })
  if (!res.ok) throw new Error(`ClickHouse HTTP ${res.status}`)
  const parsed = (await res.json()) as { data?: Record<string, unknown>[] }
  if (!Array.isArray(parsed.data)) throw new Error('ClickHouse answered without rows')
  return parsed.data
}
