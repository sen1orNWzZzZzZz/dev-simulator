"""模型客户端插口（ADR-002 P3）：默认 RuleModelClient（离线确定性规则模型）；
DEEPSEEK_API_KEY 存在时可切换 DeepSeekModelClient（占位钩子，离线环境不测——
真实 DeepSeek Harness SDK 处 Developer Preview，P3 后评估）。
"""

import os

from rule_model import RuleModel


class RuleModelClient:
    """离线默认：包一层 RuleModel，接口与真实客户端一致（answer(snapshot, message)）。"""

    name = "rule-v1"

    def __init__(self, tool_caller=None):
        self._model = RuleModel(tool_caller)

    def answer(self, snapshot, user_message):
        """@return (sections, finish_reason, prompt_tokens, completion_tokens)"""
        sections, finish = self._model.answer(snapshot, user_message)
        return sections, finish, 0, 0


class DeepSeekModelClient:
    """占位钩子：仅在 DEEPSEEK_API_KEY 存在时可实例化；P3 不接真实调用。"""

    name = "deepseek-hook"

    def __init__(self, tool_caller=None):
        if not os.environ.get("DEEPSEEK_API_KEY"):
            raise RuntimeError("DEEPSEEK_API_KEY required for DeepSeekModelClient")
        raise NotImplementedError("DeepSeek harness 接入推迟到 P3 后评估（Developer Preview）")


def default_client(tool_caller=None):
    return RuleModelClient(tool_caller)
