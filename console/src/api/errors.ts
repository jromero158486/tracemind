export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly upstream: string | undefined;

  constructor(status: number, code: string, message: string, upstream?: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.upstream = upstream;
  }
}
