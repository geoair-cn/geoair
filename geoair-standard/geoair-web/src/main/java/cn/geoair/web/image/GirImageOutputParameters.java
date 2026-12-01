package cn.geoair.web.image;

import cn.geoair.tools.image.GirImageFormat;
import cn.geoair.tools.image.GirImageFormatResolver;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 普通图片端点的输出参数适配器；仅提取参数，不写响应，也不自动拦截其他端点。
 */
public final class GirImageOutputParameters {

    private static final String FORMAT_PARAMETER = "format";

    private GirImageOutputParameters() {
    }

    /**
     * 解析显式参数与路径后缀；返回 null 时由调用方保留真实源格式。
     *
     * @param request 当前普通图片请求
     * @return 要求的格式，未指定时为 null
     */
    public static GirImageFormat resolve(HttpServletRequest request) {
        return resolve(request, null);
    }

    /**
     * 解析显式参数、图片路径后缀和业务提供的默认值，失败时抛出参数异常。
     * 调用方负责将参数异常转换为现有 HTTP 400 响应。
     *
     * @param request 当前普通图片请求
     * @param defaultFormat 业务默认格式，未知时传 null
     * @return 要求的格式，所有来源均未指定时为 null
     */
    public static GirImageFormat resolve(HttpServletRequest request, GirImageFormat defaultFormat) {
        if (request == null) {
            throw new IllegalArgumentException("图片请求不能为空");
        }
        List<String> values = new ArrayList<String>();
        Map<String, String[]> parameters = request.getParameterMap();
        if (parameters != null) {
            for (Map.Entry<String, String[]> entry : parameters.entrySet()) {
                if (FORMAT_PARAMETER.equalsIgnoreCase(entry.getKey())) {
                    String[] occurrences = entry.getValue();
                    // 参数无值仍表示一次出现，防止混合大小写或空值重复时绕过校验。
                    if (occurrences == null || occurrences.length == 0) {
                        values.add(null);
                    } else {
                        for (String occurrence : occurrences) {
                            values.add(occurrence);
                        }
                    }
                }
            }
        }
        // Servlet 参数值已经解码，不再二次解码；requestURI 保持原始编码，只交核心解码一次。
        return GirImageFormatResolver.resolve(values, request.getRequestURI(), defaultFormat);
    }
}
