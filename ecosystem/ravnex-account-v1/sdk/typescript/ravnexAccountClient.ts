/**
 * RAVNEX Ecosystem Account & Sync Client SDK (TypeScript Reference Template)
 * Target consumers: ravnex-web, ravnex-edit, ravnex-karar, ravnex-tools
 *
 * Security invariants:
 * - Publishable/anon key ONLY. Rejects service_role keys and Postgres DSNs.
 * - Explicit x-ravnex-app-id header for PostgreSQL RLS multi-app isolation.
 * - Idempotent RPC mutation with optimistic revision concurrency (no blind LWW).
 */

export type RavnexAppId =
  | 'ravnex-clip'
  | 'ravnex-edit'
  | 'ravnex-karar'
  | 'ravnex-tools'
  | 'ravnex-web';

export type SyncEntityType =
  | 'app_preferences'
  | 'production_preset'
  | 'brand_profile'
  | 'project_index'
  | 'clip_metadata'
  | 'publication_draft'
  | 'asset_index';

export interface RavnexClientConfig {
  projectUrl: string;
  publishableKey: string;
  appId: RavnexAppId;
}

export interface RavnexAuthSession {
  accessToken: string;
  refreshToken: string;
  expiresAtEpochSec: number;
  userId: string;
  email: string;
}

export interface SyncOperationInput {
  operationId: string;
  entityType: SyncEntityType;
  entityId: string;
  expectedRevision: number;
  isTombstone: boolean;
  payload: Record<string, unknown>;
  payloadHash: string;
}

export interface SyncOperationResult {
  status: 'APPLIED' | 'DUPLICATE_ACK' | 'CONFLICT' | 'TOMBSTONE_CONFLICT';
  revision: number;
  change_seq?: number;
  server_revision?: number;
  server_payload?: Record<string, unknown>;
}

const FORBIDDEN_SECRET_PATTERNS = [
  /service_role/i,
  /^postgres(ql)?:\/\//i,
  /sb_secret_/i,
];

export function validateClientConfig(config: RavnexClientConfig): void {
  let parsed: URL;
  try {
    parsed = new URL(config.projectUrl);
  } catch {
    throw new Error('Invalid projectUrl: must be a valid HTTPS URL.');
  }
  if (parsed.protocol !== 'https:' && parsed.hostname !== '127.0.0.1' && parsed.hostname !== 'localhost') {
    throw new Error('Insecure projectUrl: HTTPS is required.');
  }
  if (!config.publishableKey || config.publishableKey.trim().length < 16) {
    throw new Error('Missing or invalid publishableKey.');
  }
  for (const rx of FORBIDDEN_SECRET_PATTERNS) {
    if (rx.test(config.publishableKey) || rx.test(config.projectUrl)) {
      throw new Error('SECURITY_BLOCK: service_role/secret keys and DB DSNs are strictly forbidden in clients.');
    }
  }
}

export class RavnexAccountClient {
  private readonly baseUrl: string;
  private readonly publishableKey: string;
  private readonly appId: RavnexAppId;

  constructor(config: RavnexClientConfig) {
    validateClientConfig(config);
    this.baseUrl = config.projectUrl.replace(/\/+$/, '');
    this.publishableKey = config.publishableKey.trim();
    this.appId = config.appId;
  }

  private headers(accessToken?: string): Record<string, string> {
    const h: Record<string, string> = {
      apikey: this.publishableKey,
      'Content-Type': 'application/json',
      'x-ravnex-app-id': this.appId,
    };
    if (accessToken) {
      h.Authorization = `Bearer ${accessToken}`;
    }
    return h;
  }

  async signInWithPassword(email: string, password: string): Promise<RavnexAuthSession> {
    const res = await fetch(`${this.baseUrl}/auth/v1/token?grant_type=password`, {
      method: 'POST',
      headers: this.headers(),
      body: JSON.stringify({ email, password }),
    });
    if (!res.ok) {
      throw new Error(`Sign-in failed (${res.status}): ${await res.text()}`);
    }
    const json = (await res.json()) as {
      access_token: string;
      refresh_token: string;
      expires_in: number;
      user: { id: string; email: string };
    };
    return {
      accessToken: json.access_token,
      refreshToken: json.refresh_token,
      expiresAtEpochSec: Math.floor(Date.now() / 1000) + (json.expires_in ?? 3600),
      userId: json.user.id,
      email: json.user.email,
    };
  }

  async refreshSession(refreshToken: string): Promise<RavnexAuthSession> {
    const res = await fetch(`${this.baseUrl}/auth/v1/token?grant_type=refresh_token`, {
      method: 'POST',
      headers: this.headers(),
      body: JSON.stringify({ refresh_token: refreshToken }),
    });
    if (!res.ok) {
      throw new Error(`Refresh failed (${res.status})`);
    }
    const json = (await res.json()) as {
      access_token: string;
      refresh_token: string;
      expires_in: number;
      user: { id: string; email: string };
    };
    return {
      accessToken: json.access_token,
      refreshToken: json.refresh_token,
      expiresAtEpochSec: Math.floor(Date.now() / 1000) + (json.expires_in ?? 3600),
      userId: json.user.id,
      email: json.user.email,
    };
  }

  async applySyncOperation(
    accessToken: string,
    op: SyncOperationInput
  ): Promise<SyncOperationResult> {
    const res = await fetch(`${this.baseUrl}/rest/v1/rpc/ravnex_apply_sync_operation`, {
      method: 'POST',
      headers: this.headers(accessToken),
      body: JSON.stringify({
        p_operation_id: op.operationId,
        p_app_id: this.appId,
        p_entity_type: op.entityType,
        p_entity_id: op.entityId,
        p_expected_revision: op.expectedRevision,
        p_is_tombstone: op.isTombstone,
        p_payload: op.payload,
        p_payload_hash: op.payloadHash,
      }),
    });
    if (!res.ok) {
      throw new Error(`Sync operation failed (${res.status}): ${await res.text()}`);
    }
    return (await res.json()) as SyncOperationResult;
  }

  async pullChanges(accessToken: string, afterSeq: number, limit = 100): Promise<unknown[]> {
    const url =
      `${this.baseUrl}/rest/v1/sync_changes?app_id=eq.${encodeURIComponent(this.appId)}` +
      `&seq=gt.${Math.max(0, Math.floor(afterSeq))}&order=seq.asc&limit=${Math.min(500, Math.max(1, limit))}`;
    const res = await fetch(url, {
      method: 'GET',
      headers: this.headers(accessToken),
    });
    if (!res.ok) {
      throw new Error(`Pull changes failed (${res.status})`);
    }
    return (await res.json()) as unknown[];
  }
}
