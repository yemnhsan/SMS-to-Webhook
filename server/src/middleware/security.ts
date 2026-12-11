import { Request, Response, NextFunction } from 'express';

/** Adds baseline HTTP security headers to every response. */
export function securityHeaders(_req: Request, res: Response, next: NextFunction): void {
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'DENY');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.setHeader('X-XSS-Protection', '0');
  res.setHeader('Permissions-Policy', 'geolocation=(), microphone=(), camera=()');
  next();
}

interface RateBucket {
  count: number;
  resetAt: number;
}

/**
 * Simple in-memory fixed-window rate limiter keyed by IP + prefix.
 * Suitable for single-instance / self-hosted deployments.
 */
export function createRateLimiter(options: {
  windowMs: number;
  max: number;
  keyPrefix: string;
}) {
  const buckets = new Map<string, RateBucket>();

  return (req: Request, res: Response, next: NextFunction): void => {
    const now = Date.now();
    // Periodically prune expired buckets to avoid unbounded growth
    if (buckets.size > 5000) {
      for (const [k, v] of buckets) {
        if (v.resetAt <= now) buckets.delete(k);
      }
    }

    const ip = req.ip || req.socket.remoteAddress || 'unknown';
    const key = `${options.keyPrefix}:${ip}`;
    const existing = buckets.get(key);

    if (!existing || existing.resetAt <= now) {
      buckets.set(key, { count: 1, resetAt: now + options.windowMs });
      res.setHeader('X-RateLimit-Limit', String(options.max));
      res.setHeader('X-RateLimit-Remaining', String(Math.max(0, options.max - 1)));
      next();
      return;
    }

    existing.count += 1;
    const remaining = Math.max(0, options.max - existing.count);
    res.setHeader('X-RateLimit-Limit', String(options.max));
    res.setHeader('X-RateLimit-Remaining', String(remaining));

    if (existing.count > options.max) {
      const retryAfterSec = Math.ceil((existing.resetAt - now) / 1000);
      res.setHeader('Retry-After', String(Math.max(1, retryAfterSec)));
      res.status(429).json({
        success: false,
        message: 'Too many requests. Please slow down and try again.'
      });
      return;
    }

    next();
  };
}

/**
 * In-memory nonce / signature replay cache with TTL.
 */
export class ReplayGuard {
  private seen = new Map<string, number>();

  constructor(private readonly ttlMs: number) {}

  /** Returns true if key is new (allowed), false if already seen (replay). */
  checkAndRemember(key: string): boolean {
    const now = Date.now();
    if (this.seen.size > 10000) {
      for (const [k, exp] of this.seen) {
        if (exp <= now) this.seen.delete(k);
      }
    }
    const exp = this.seen.get(key);
    if (exp && exp > now) {
      return false;
    }
    this.seen.set(key, now + this.ttlMs);
    return true;
  }
}
