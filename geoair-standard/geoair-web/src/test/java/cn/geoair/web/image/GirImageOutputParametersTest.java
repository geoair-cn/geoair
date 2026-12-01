package cn.geoair.web.image;

import cn.geoair.tools.image.GirImageFormat;
import cn.geoair.web.mime.GirImageMime;
import org.junit.Test;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

/** J8 Servlet 参数适配测试，不启动容器或引入请求模拟组件。 */
public class GirImageOutputParametersTest {

    @Test
    public void absentFormatKeepsSourceOrUsesBusinessDefault() {
        HttpServletRequest request = request("/tiles/1/2/3", parameters());
        assertNull(GirImageOutputParameters.resolve(request));
        assertSame(GirImageFormat.JPEG, GirImageOutputParameters.resolve(request, GirImageFormat.JPEG));
    }

    @Test
    public void emptyAndWhitespaceParametersUseSuffixOrDefault() {
        for (String empty : new String[] {"", "   ", null}) {
            assertSame(GirImageFormat.JPEG,
                    GirImageOutputParameters.resolve(request("/tiles/3.jpg", parameters("format", empty))));
            assertSame(GirImageFormat.PNG,
                    GirImageOutputParameters.resolve(request("/tiles/3", parameters("format", empty)), GirImageFormat.PNG));
            assertNull(GirImageOutputParameters.resolve(request("/tiles/3", parameters("format", empty))));
        }
    }

    @Test
    public void explicitAliasesAndMimeNamesIgnoreCaseAndWhitespace() {
        for (String value : new String[] {"jpg", "JPEG", " image/jpeg ", "IMAGE/JPG"}) {
            assertSame(GirImageFormat.JPEG,
                    GirImageOutputParameters.resolve(request("/tiles/3", parameters("FORMAT", value)), GirImageFormat.PNG));
        }
        assertSame(GirImageFormat.PNG,
                GirImageOutputParameters.resolve(request("/tiles/3", parameters("FoRmAt", "image/png"))));
    }

    @Test
    public void suffixTakesPriorityOverBusinessDefault() {
        assertSame(GirImageFormat.PNG,
                GirImageOutputParameters.resolve(request("/tiles/3.PNG", parameters()), GirImageFormat.JPEG));
    }

    @Test
    public void equivalentJpegParameterAndSuffixAreAllowed() {
        assertSame(GirImageFormat.JPEG,
                GirImageOutputParameters.resolve(request("/tiles/3.JPEG", parameters("format", "jpg"))));
    }

    @Test
    public void incompatibleParameterAndSuffixAreRejected() {
        reject(request("/tiles/3.png", parameters("format", "jpg")));
    }

    @Test
    public void duplicateValuesIncludingIdenticalOnesAreRejected() {
        reject(request("/tiles/3", parameters("format", "png", "png")));
        reject(request("/tiles/3", parameters("format", "", "")));
    }

    @Test
    public void mixedCaseDuplicateKeysAreRejected() {
        Map<String, String[]> values = parameters("format", "png");
        values.put("FORMAT", new String[] {"png"});
        reject(request("/tiles/3", values));
    }

    @Test
    public void emptyOccurrenceStillParticipatesInDuplicateCheck() {
        Map<String, String[]> values = parameters("format");
        values.put("FORMAT", new String[] {""});
        reject(request("/tiles/3", values));
        values = parameters("format", (String[]) null);
        values.put("FORMAT", new String[] {"png"});
        reject(request("/tiles/3", values));
    }

    @Test
    public void unsupportedExplicitFormatIsRejected() {
        reject(request("/tiles/3", parameters("format", "webp")));
        reject(request("/tiles/3", parameters("format", "not-an-image")));
    }

    @Test
    public void rawPathIsPercentDecodedExactlyOnce() {
        assertSame(GirImageFormat.PNG,
                GirImageOutputParameters.resolve(request("/tiles/3.%70%6Eg", parameters())));
        assertSame(GirImageFormat.JPEG,
                GirImageOutputParameters.resolve(request("/tiles/3.%2570ng", parameters()), GirImageFormat.JPEG));
    }

    @Test
    public void literalPlusInPathDoesNotBecomeWhitespace() {
        assertSame(GirImageFormat.PNG,
                GirImageOutputParameters.resolve(request("/tiles/a+b.png", parameters())));
    }

    @Test
    public void alreadyDecodedServletParameterIsNotDecodedAgain() {
        reject(request("/tiles/3", parameters("format", "image%2Fpng")));
    }

    @Test
    public void malformedPathEscapeIsRejected() {
        reject(request("/tiles/3.%7", parameters()));
    }

    @Test
    public void unrelatedParametersAndSuffixesDoNotInventPng() {
        assertNull(GirImageOutputParameters.resolve(request("/api/config.json", parameters("otherFormat", "png"))));
        assertNull(GirImageOutputParameters.resolve(request("/tiles/png/3", parameters())));
    }

    @Test
    public void missingRequestIsRejected() {
        reject(null);
    }

    @Test
    public void mimeMappingUsesExistingSingletonsWithoutChangingOtherFormats() {
        assertSame(GirImageMime.png, GirImageMime.fromImageFormat(GirImageFormat.PNG));
        assertSame(GirImageMime.jpeg, GirImageMime.fromImageFormat(GirImageFormat.JPEG));
        assertEquals("image/jpeg", GirImageMime.fromImageFormat(GirImageFormat.JPEG).getMimeType());
        assertEquals("image/png8", GirImageMime.png8.getFormat());
        assertEquals("image/webp", GirImageMime.webp.getMimeType());
        assertEquals("image/gif", GirImageMime.gif.getMimeType());
    }

    @Test
    public void unknownActualMimeDoesNotFallbackToPng() {
        try {
            GirImageMime.fromImageFormat(null);
            fail("未知实际格式不能默认返回 PNG");
        } catch (IllegalArgumentException expected) {
            assertEquals("图片实际格式尚未确定", expected.getMessage());
        }
    }

    private static Map<String, String[]> parameters(String... keyAndFirstValues) {
        Map<String, String[]> values = new LinkedHashMap<String, String[]>();
        if (keyAndFirstValues.length > 0) {
            String[] entries = new String[keyAndFirstValues.length - 1];
            System.arraycopy(keyAndFirstValues, 1, entries, 0, entries.length);
            values.put(keyAndFirstValues[0], entries);
        }
        return values;
    }

    private static Map<String, String[]> parameters(String key, String[] entries) {
        Map<String, String[]> values = new LinkedHashMap<String, String[]>();
        values.put(key, entries);
        return values;
    }

    private static HttpServletRequest request(final String uri, final Map<String, String[]> parameters) {
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if ("getParameterMap".equals(method.getName())) return parameters;
                if ("getRequestURI".equals(method.getName())) return uri;
                if ("toString".equals(method.getName())) return "图片参数测试请求";
                if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                if ("equals".equals(method.getName())) return proxy == args[0];
                throw new UnsupportedOperationException(method.getName());
            }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(
                GirImageOutputParametersTest.class.getClassLoader(), new Class<?>[] {HttpServletRequest.class}, handler);
    }

    private static void reject(HttpServletRequest request) {
        try {
            GirImageOutputParameters.resolve(request);
            fail("应拒绝无效的图片参数");
        } catch (IllegalArgumentException expected) {
            if (expected.getMessage() == null || expected.getMessage().isEmpty()) {
                fail("参数错误应包含明确原因");
            }
        }
    }
}
