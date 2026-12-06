/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  The ASF licenses this file to You
 * under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.  For additional information regarding
 * copyright in this work, please see the NOTICE file in the top level
 * directory of this distribution.
 */

package org.apache.roller.weblogger.util;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;


/**
 * Utility for deailing with mediacast files.
 */
public final class MediacastUtil {
    
    private static final Log LOG = LogFactory.getLog(MediacastUtil.class);
    
    public static final int BAD_URL = 1;
    public static final int CHECK_FAILED = 2;
    public static final int BAD_RESPONSE = 3;
    public static final int INCOMPLETE = 4;
    
    
    // non-instantiable
    private MediacastUtil() {}
    
    
    /**
     * Validate a Mediacast resource.
     */
    public static MediacastResource lookupResource(String url)
            throws MediacastException {
        
        if(url == null || url.isBlank()) {
            return null;
        }
        
        MediacastResource resource = null;
        try {
            URL target = new URL(url);
            URI targetUri;
            try {
                targetUri = target.toURI();
            } catch (URISyntaxException e) {
                throw malformedUrl(e);
            }
            String scheme = targetUri.getScheme();
            String host = targetUri.getHost();
            int port = targetUri.getPort();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    || host == null || host.isBlank() || targetUri.getRawUserInfo() != null
                    || port == 0 || port > 65535) {
                throw malformedUrl(null);
            }

            InetAddress[] addresses;
            try {
                addresses = InetAddress.getAllByName(host);
            } catch (IOException e) {
                throw malformedUrl(e);
            }
            if (addresses.length == 0) {
                throw malformedUrl(null);
            }
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    throw malformedUrl(null);
                }
            }

            InetAddress destination = addresses[0];
            URI pinnedUri;
            try {
                pinnedUri = new URI(scheme, null, destination.getHostAddress(), port,
                        targetUri.getPath(), targetUri.getQuery(), null);
            } catch (URISyntaxException e) {
                throw malformedUrl(e);
            }
            HttpURLConnection con = (HttpURLConnection) pinnedUri.toURL().openConnection();
            con.setInstanceFollowRedirects(false);
            String hostHeader = (host.indexOf(':') >= 0 ? "[" + host + "]" : host)
                    + (port == -1 ? "" : ":" + port);
            con.setRequestProperty("Host", hostHeader);
            if (scheme.equalsIgnoreCase("https")) {
                HttpsURLConnection httpsCon = (HttpsURLConnection) con;
                httpsCon.setSSLSocketFactory(
                        new PinnedSSLSocketFactory(HttpsURLConnection.getDefaultSSLSocketFactory(), host, destination));
                httpsCon.setHostnameVerifier((ignored, session) ->
                        HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session));
            }
            con.setRequestMethod("HEAD");
            int response = con.getResponseCode();
            String message = con.getResponseMessage();
            
            if(response != 200) {
                LOG.debug("Mediacast error " + response + ":" + message + " from url " + url);
                throw new MediacastException(BAD_RESPONSE, "weblogEdit.mediaCastResponseError");
            } else {
                String contentType = con.getContentType();
                long length = con.getContentLength();
                
                if(contentType == null || length == -1) {
                    LOG.debug("Response valid, but contentType or length is invalid");
                    throw new MediacastException(INCOMPLETE, "weblogEdit.mediaCastLacksContentTypeOrLength");
                }
                
                resource = new MediacastResource(url, contentType, length);
                LOG.debug("Valid mediacast resource = " + resource.toString());
                
            }
        } catch (MalformedURLException mfue) {
            LOG.debug("Malformed MediaCast url: " + url);
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", mfue);
        } catch (Exception e) {
            LOG.error("ERROR while checking MediaCast URL: " + url + ": " + e.getMessage());
            throw new MediacastException(CHECK_FAILED, "weblogEdit.mediaCastFailedFetchingInfo", e);
        }      
        return resource;
    }

    private static MalformedURLException malformedUrl(Throwable cause) {
        MalformedURLException exception = new MalformedURLException("Invalid MediaCast URL");
        if (cause != null) {
            exception.initCause(cause);
        }
        return exception;
    }

    private static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            long value = ((bytes[0] & 0xffL) << 24) | ((bytes[1] & 0xffL) << 16)
                    | ((bytes[2] & 0xffL) << 8) | (bytes[3] & 0xffL);
            return !inIpv4Range(value, 0x00000000L, 8)
                    && !inIpv4Range(value, 0x64400000L, 10)
                    && !inIpv4Range(value, 0x7f000000L, 8)
                    && !inIpv4Range(value, 0xa9fe0000L, 16)
                    && !inIpv4Range(value, 0xc0000000L, 24)
                    && !inIpv4Range(value, 0xc0000200L, 24)
                    && !inIpv4Range(value, 0xc0586300L, 24)
                    && !inIpv4Range(value, 0xc0a80000L, 16)
                    && !inIpv4Range(value, 0xc6120000L, 15)
                    && !inIpv4Range(value, 0xc6336400L, 24)
                    && !inIpv4Range(value, 0xcb007100L, 24)
                    && !inIpv4Range(value, 0xe0000000L, 4)
                    && !inIpv4Range(value, 0xf0000000L, 4);
        }

        if (bytes.length == 16) {
            boolean globalUnicast = (bytes[0] & 0xe0) == 0x20;
            boolean specialPurpose = (bytes[0] & 0xff) == 0x20
                    && ((bytes[1] & 0xff) == 0x01 && (bytes[2] & 0xfe) == 0x00
                    || (bytes[1] & 0xff) == 0x02);
            return globalUnicast && !specialPurpose;
        }
        return false;
    }

    private static boolean inIpv4Range(long address, long rangeStart, int prefixLength) {
        long mask = 0xffffffffL << (32 - prefixLength) & 0xffffffffL;
        return (address & mask) == (rangeStart & mask);
    }

    private static final class PinnedSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String hostname;
        private final InetAddress destination;

        private PinnedSSLSocketFactory(SSLSocketFactory delegate, String hostname, InetAddress destination) {
            this.delegate = delegate;
            this.hostname = hostname;
            this.destination = destination;
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(destination, port));
            return delegate.createSocket(socket, hostname, port, true);
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            if (!destination.equals(socket.getInetAddress())) {
                throw new IOException("Unexpected TLS destination");
            }
            return delegate.createSocket(socket, hostname, port, autoClose);
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException {
            throw new IOException("Unpinned TLS connection method is not supported");
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            throw new IOException("Unpinned TLS connection method is not supported");
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort)
                throws IOException {
            throw new IOException("Unpinned TLS connection method is not supported");
        }
    }
    
}
