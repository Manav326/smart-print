const verifiedLocalOriginByAgentId = new Map<string, string>();
const DEFAULT_LOCAL_AGENT_CACHE_KEY = "__default__";

export function rememberVerifiedLocalEndpoint(agentDeviceId: string | undefined, origin: string): void {
  const normalized = origin.trim().replace(/\/+$/, "");
  if (!normalized) return;
  const key = agentDeviceId?.trim() || DEFAULT_LOCAL_AGENT_CACHE_KEY;
  verifiedLocalOriginByAgentId.set(key, normalized);
  if (key !== DEFAULT_LOCAL_AGENT_CACHE_KEY) {
    verifiedLocalOriginByAgentId.set(DEFAULT_LOCAL_AGENT_CACHE_KEY, normalized);
  }
}

export function orderLocalAgentEndpoints(
  agentDeviceId: string | undefined,
  endpoints: readonly string[]
): string[] {
  const key = agentDeviceId?.trim() || DEFAULT_LOCAL_AGENT_CACHE_KEY;
  const preferred = verifiedLocalOriginByAgentId.get(key)
    ?? verifiedLocalOriginByAgentId.get(DEFAULT_LOCAL_AGENT_CACHE_KEY);
  if (!preferred) return [...endpoints];
  const prioritized: string[] = [];
  const rest: string[] = [];
  for (const value of endpoints) {
    const normalized = value.trim().replace(/\/+$/, "");
    if (normalized.localeCompare(preferred, undefined, { sensitivity: "accent" }) === 0 ||
        normalized.toLowerCase() === preferred.toLowerCase()) {
      prioritized.push(value);
    } else {
      rest.push(value);
    }
  }
  return [...prioritized, ...rest];
}
