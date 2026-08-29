package com.example.devsim.api;

import com.example.devsim.auth.config.QaScopedTokenFilter;
import com.example.devsim.runtime.application.qa.QaContextGatewayService;
import com.example.devsim.runtime.application.qa.QaScopedTokenService;
import com.example.devsim.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 内网 Context Gateway（ADR-002 D4）：qa-agent sidecar 的三只读工具端点。
 * 永不暴露到公网（部署侧 nginx 不得代理 /internal/*）；鉴权只认轮次级
 * scoped token（{@link QaScopedTokenFilter}），实例身份只从 token scope 解析。
 */
@RestController
@RequestMapping("/internal/qa-context/tools")
@Profile("!cli")
public class QaContextGatewayController {

    private final QaContextGatewayService gateway;

    public QaContextGatewayController(QaContextGatewayService gateway) {
        this.gateway = gateway;
    }

    @PostMapping("/{tool}")
    public ApiResponse<Map<String, Object>> call(@PathVariable String tool,
                                                 @RequestBody(required = false) Map<String, Object> args,
                                                 HttpServletRequest request) {
        Object scope = request.getAttribute(QaScopedTokenFilter.SCOPE_ATTRIBUTE);
        if (!(scope instanceof QaScopedTokenService.QaScope qaScope)) {
            // 过滤器已拦截；双保险
            throw ApiException.unauthorized("QA_SCOPED_TOKEN_INVALID", "Valid turn-scoped token required");
        }
        return ApiResponse.of(gateway.callTool(qaScope, tool, args), request);
    }
}
