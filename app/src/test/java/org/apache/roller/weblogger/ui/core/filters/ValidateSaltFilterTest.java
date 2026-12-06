package org.apache.roller.weblogger.ui.core.filters;

import org.apache.roller.weblogger.config.WebloggerConfig;
import org.apache.roller.weblogger.pojos.User;
import org.apache.roller.weblogger.ui.core.RollerSession;
import org.apache.roller.weblogger.ui.rendering.util.cache.SaltCache;
import org.apache.roller.weblogger.util.MediacastResource;
import org.apache.roller.weblogger.util.MediacastUtil;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.MockitoAnnotations;

import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

public class ValidateSaltFilterTest {

    private ValidateSaltFilter filter;

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private FilterChain chain;

    @Mock
    private RollerSession rollerSession;

    @Mock
    private SaltCache saltCache;

    @BeforeEach
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        filter = new ValidateSaltFilter();
    }

    @Test
    public void testDoFilterWithGetMethod() throws Exception {
        when(request.getMethod()).thenReturn("GET");
        StringBuffer requestURL = new StringBuffer("https://example.com/app/ignoredurl");
        when(request.getRequestURL()).thenReturn(requestURL);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    public void testDoFilterWithPostMethodAndValidSalt() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(rollerSession);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);

            when(request.getMethod()).thenReturn("POST");
            when(request.getParameter("salt")).thenReturn("validSalt");
            when(saltCache.get("validSalt")).thenReturn("userId");
            when(rollerSession.getAuthenticatedUser()).thenReturn(new TestUser("userId"));
            StringBuffer requestURL = new StringBuffer("https://example.com/app/ignoredurl");
            when(request.getRequestURL()).thenReturn(requestURL);

            filter.doFilter(request, response, chain);

            verify(chain).doFilter(request, response);
            verify(saltCache).remove("validSalt");
        }
    }

    @Test
    public void testDoFilterWithPostMethodAndInvalidSalt() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(rollerSession);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);

            when(request.getMethod()).thenReturn("POST");
            when(request.getParameter("salt")).thenReturn("invalidSalt");
            when(saltCache.get("invalidSalt")).thenReturn(null);
            StringBuffer requestURL = new StringBuffer("https://example.com/app/ignoredurl");
            when(request.getRequestURL()).thenReturn(requestURL);

            assertThrows(ServletException.class, () -> {
                filter.doFilter(request, response, chain);
            });
        }
    }

    @Test
    public void testDoFilterWithPostMethodAndMismatchedUserId() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(rollerSession);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);

            when(request.getMethod()).thenReturn("POST");
            when(request.getParameter("salt")).thenReturn("validSalt");
            when(saltCache.get("validSalt")).thenReturn("differentUserId");
            when(rollerSession.getAuthenticatedUser()).thenReturn(new TestUser("userId"));
            StringBuffer requestURL = new StringBuffer("https://example.com/app/ignoredurl");
            when(request.getRequestURL()).thenReturn(requestURL);

            assertThrows(ServletException.class, () -> {
                filter.doFilter(request, response, chain);
            });
        }
    }

    @Test
    public void testDoFilterWithPostMethodAndNullRollerSession() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(null);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);

            when(request.getMethod()).thenReturn("POST");
            when(request.getParameter("salt")).thenReturn("validSalt");
            when(saltCache.get("validSalt")).thenReturn("");
            StringBuffer requestURL = new StringBuffer("https://example.com/app/ignoredurl");
            when(request.getRequestURL()).thenReturn(requestURL);

            filter.doFilter(request, response, chain);

            verify(saltCache, never()).remove("validSalt");
        }
    }

    @Test
    public void testDoFilterWithIgnoredURL() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class);
             MockedStatic<WebloggerConfig> mockedWebloggerConfig = mockStatic(WebloggerConfig.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(rollerSession);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);
            mockedWebloggerConfig.when(() -> WebloggerConfig.getProperty("salt.ignored.urls"))
                    .thenReturn("https://example.com/app/ignoredurl?param1=value1&m2=value2");

            when(request.getMethod()).thenReturn("POST");
            StringBuffer requestURL = new StringBuffer("https://example.com/app/ignoredurl");
            when(request.getRequestURL()).thenReturn(requestURL);
            when(request.getQueryString()).thenReturn("param1=value1&m2=value2");
            when(request.getParameter("salt")).thenReturn(null);  // No salt provided

            filter.init(mock(FilterConfig.class));
            filter.doFilter(request, response, chain);

            verify(chain).doFilter(request, response);
            verify(saltCache, never()).get(anyString());
            verify(saltCache, never()).remove(anyString());
        }
    }

    @Test
    public void testLookupResourceRejectsMixedPublicAndUnsafeAddressesBeforeRequest() throws Exception {
        String previousHosts = System.getProperty("roller.mediacast.allowedHosts");
        System.setProperty("roller.mediacast.allowedHosts", "media.example");
        try {
            DnsResolver resolver = mock(DnsResolver.class);
            when(resolver.resolve("media.example")).thenReturn(new InetAddress[] {
                    InetAddress.getByName("8.8.8.8"), InetAddress.getByName("127.0.0.1"),
                    InetAddress.getByName("10.0.0.1") });
            AtomicInteger requests = new AtomicInteger();

            InvocationTargetException exception = assertThrows(InvocationTargetException.class,
                    () -> invokeMediacastSeam("http://media.example/audio.mp3", resolver, requests));

            assertNotNull(exception.getCause());
            verify(resolver, times(1)).resolve("media.example");
            assertEquals(0, requests.get());
        } finally {
            restoreAllowedHosts(previousHosts);
        }
    }

    @Test
    public void testLookupResourceUsesValidatedAddressForPermittedHttpsUrl() throws Exception {
        String previousHosts = System.getProperty("roller.mediacast.allowedHosts");
        System.setProperty("roller.mediacast.allowedHosts", "media.example");
        try {
            DnsResolver resolver = mock(DnsResolver.class);
            InetAddress safeAddress = InetAddress.getByName("8.8.8.8");
            InetAddress unsafeAlternate = InetAddress.getByName("10.0.0.1");
            when(resolver.resolve("media.example")).thenReturn(new InetAddress[] { safeAddress },
                    new InetAddress[] { unsafeAlternate });
            AtomicInteger requests = new AtomicInteger();

            MediacastResource resource = (MediacastResource) invokeMediacastSeam(
                    "https://media.example/audio.mp3", resolver, requests);

            assertNotNull(resource);
            assertEquals("https://media.example/audio.mp3", resource.getUrl());
            assertEquals("audio/mpeg", resource.getContentType());
            assertEquals(1234L, resource.getLength());
            verify(resolver, times(1)).resolve("media.example");
            assertEquals(1, requests.get());
        } finally {
            restoreAllowedHosts(previousHosts);
        }
    }

    private Object invokeMediacastSeam(String url, DnsResolver resolver, AtomicInteger requests) throws Exception {
        Class<?> executorType = Class.forName("org.apache.roller.weblogger.util.MediacastUtil$RequestExecutor");
        Object executor = Proxy.newProxyInstance(executorType.getClassLoader(), new Class<?>[] { executorType },
                (proxy, method, args) -> {
                    requests.incrementAndGet();
                    URI uri = (URI) args[0];
                    InetAddress[] pinnedAddresses = (InetAddress[]) args[1];
                    DnsResolver connectionResolver = (DnsResolver) args[2];
                    assertEquals("https", uri.getScheme());
                    assertEquals("media.example", uri.getHost());
                    assertEquals(1, pinnedAddresses.length);
                    assertEquals("8.8.8.8", pinnedAddresses[0].getHostAddress());
                    assertEquals("8.8.8.8", connectionResolver.resolve("media.example")[0].getHostAddress());
                    return new String[] { "200", "OK", "audio/mpeg", "1234" };
                });
        Method lookup = MediacastUtil.class.getDeclaredMethod("lookupResource", String.class,
                DnsResolver.class, executorType);
        lookup.setAccessible(true);
        return lookup.invoke(null, url, resolver, executor);
    }

    private void restoreAllowedHosts(String previousHosts) {
        if (previousHosts == null) {
            System.clearProperty("roller.mediacast.allowedHosts");
        } else {
            System.setProperty("roller.mediacast.allowedHosts", previousHosts);
        }
    }

    private static class TestUser extends User {
        private final String id;

        TestUser(String id) {
            this.id = id;
        }

        @Override
        public String getId() {
            return id;
        }
    }
}
