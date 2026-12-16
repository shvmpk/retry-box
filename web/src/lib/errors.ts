import { ApiError, NetworkError } from "@/lib/api"

export function describeError(error: Error | null): string {
  if (!error) {
    return ""
  }
  if (error instanceof ApiError) {
    return error.detail ? `${error.title}. ${error.detail}` : error.title
  }
  if (error instanceof NetworkError) {
    return error.message
  }
  return error.message
}
