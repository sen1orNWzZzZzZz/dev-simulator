import { describe, expect, it } from 'vitest';
import { appendStreamToken } from '../utils/qaStream';

describe('appendStreamToken（FE-001 回归：token 之间不得插入换行）', () => {
  it('空前缀直接返回 chunk', () => {
    expect(appendStreamToken('', '你好')).toBe('你好');
  });

  it('token 直接首尾相接，不加换行', () => {
    let text = '';
    for (const chunk of ['你', '好', '，', '世', '界']) {
      text = appendStreamToken(text, chunk);
    }
    expect(text).toBe('你好，世界');
  });

  it('token 自带的换行原样保留', () => {
    let text = '';
    for (const chunk of ['第一行\n', '第二行']) {
      text = appendStreamToken(text, chunk);
    }
    expect(text).toBe('第一行\n第二行');
  });
});
