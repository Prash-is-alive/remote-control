import { API_BASE } from './config.js';

export class ApiError extends Error {}

/** Call the backend. Resolves to the JSON body; rejects with ApiError carrying a readable message. */
export async function api(path, { method = 'GET', body } = {}) {
    let res;
    try {
        res = await fetch(API_BASE + path, {
            method,
            headers: body ? { 'Content-Type': 'application/json' } : undefined,
            body: body ? JSON.stringify(body) : undefined,
        });
    } catch {
        throw new ApiError('Backend not reachable on port 8000');
    }
    let data = {};
    try {
        data = await res.json();
    } catch { /* empty or non-JSON body */ }
    if (!res.ok) throw new ApiError(data.message || `Error ${res.status}`);
    return data;
}

export const iconUrl = id => `${API_BASE}/tv/icon/${encodeURIComponent(id)}`;
