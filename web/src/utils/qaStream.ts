/**
 * FE-001 QA 流式 token 拼接（纯函数，可单测）。
 * 历史 bug：`prev + (prev ? '\n' : '') + chunk` 给每个 token 之间插了换行，
 * 渲染出来一字一行。SSE token 是原始文本片段，直接首尾相接即可——
 * 换行符本身就在 token 内容里。
 */
export function appendStreamToken(prev: string, chunk: string): string {
  return prev + chunk;
}
