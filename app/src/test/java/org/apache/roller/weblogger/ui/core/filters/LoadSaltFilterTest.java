package org.apache.roller.weblogger.ui.core.filters;

import org.apache.roller.weblogger.config.WebloggerConfig;
import org.apache.roller.weblogger.pojos.User;
import org.apache.roller.weblogger.ui.core.RollerSession;
import org.apache.roller.weblogger.ui.rendering.util.cache.SaltCache;
import org.apache.roller.weblogger.util.MediacastException;
import org.apache.roller.weblogger.util.MediacastUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.MockitoAnnotations;

import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

public class LoadSaltFilterTest {

    private LoadSaltFilter filter;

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
        MockitoAnnotations.initMocks(this);
        filter = new LoadSaltFilter();
    }

    @Test
    public void testDoFilterGeneratesSalt() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(rollerSession);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);

            when(rollerSession.getAuthenticatedUser()).thenReturn(new TestUser("userId"));

            filter.doFilter(request, response, chain);

            verify(request).setAttribute(eq("salt"), anyString());
            verify(saltCache).put(anyString(), eq("userId"));
            verify(chain).doFilter(request, response);
        }
    }

    @Test
    public void testMediacastLookupRejectsUnlistedHost() {
        try (MockedStatic<WebloggerConfig> mockedWebloggerConfig = mockStatic(WebloggerConfig.class)) {
            mockedWebloggerConfig.when(() -> WebloggerConfig.getProperty("mediacast.allowed.hosts"))
                    .thenReturn("trusted.example.com");

            MediacastException exception = assertThrows(MediacastException.class,
                    () -> MediacastUtil.lookupResource("http://169.254.169.254/latest/meta-data/"));

            assertEquals(MediacastUtil.BAD_URL, exception.getErrorCode());
        }
    }

    @Test
    public void testDoFilterWithNullRollerSession() throws Exception {
        try (MockedStatic<RollerSession> mockedRollerSession = mockStatic(RollerSession.class);
             MockedStatic<SaltCache> mockedSaltCache = mockStatic(SaltCache.class)) {

            mockedRollerSession.when(() -> RollerSession.getRollerSession(request)).thenReturn(null);
            mockedSaltCache.when(SaltCache::getInstance).thenReturn(saltCache);

            filter.doFilter(request, response, chain);

            verify(request, never()).setAttribute(eq("salt"), anyString());
            verify(saltCache, never()).put(anyString(), anyString());
            verify(chain).doFilter(request, response);
        }
    }

    private static class TestUser extends User {
        private final String id;

        TestUser(String id) {
            this.id = id;
        }

        public String getId() {
            return id;
        }
    }
}
