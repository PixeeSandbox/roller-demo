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
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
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
            InetAddress address = validateUrl(target);
            String addressHost = address.getHostAddress();
            if (address instanceof Inet6Address) {
                addressHost = "[" + addressHost + "]";
            }
            URL pinnedTarget = new URL(target.getProtocol(), addressHost, target.getPort(), target.getFile());
            HttpURLConnection con = (HttpURLConnection) pinnedTarget.openConnection();
            if (con instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) con;
                String hostname = getHostname(target);
                https.setSSLSocketFactory(new PinnedSSLSocketFactory(
                        https.getSSLSocketFactory(), hostname));
                https.setHostnameVerifier((ignored, session) ->
                        HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session));
            }
            String hostHeader = target.getHost();
            if (getHostname(target).contains(":") && !hostHeader.startsWith("[")) {
                hostHeader = "[" + hostHeader + "]";
            }
            int port = target.getPort();
            if (port != -1 && port != target.getDefaultPort()) {
                hostHeader += ":" + port;
            }
            con.setRequestProperty("Host", hostHeader);
            con.setInstanceFollowRedirects(false);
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
        } catch (MediacastException e) {
            throw e;
        } catch (Exception e) {
            LOG.error("ERROR while checking MediaCast URL: " + url + ": " + e.getMessage());
            throw new MediacastException(CHECK_FAILED, "weblogEdit.mediaCastFailedFetchingInfo", e);
        }      
        return resource;
    }

    private static String getHostname(URL target) {
        String host = target.getHost();
        if (host != null && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static InetAddress validateUrl(URL target) throws MediacastException {
        String protocol = target.getProtocol();
        String host = getHostname(target);
        if (!("http".equalsIgnoreCase(protocol) || "https".equalsIgnoreCase(protocol))
                || host == null || host.isBlank()) {
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed");
        }

        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new UnknownHostException(host);
            }
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed");
                }
            }
            return addresses[0];
        } catch (MediacastException e) {
            throw e;
        } catch (Exception e) {
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", e);
        }
    }

    private static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }

        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first != 0 && first < 224
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 192 && second == 0 && (third == 0 || third == 2))
                    && !(first == 192 && second == 88 && third == 99)
                    && !(first == 198 && (second == 18 || second == 19))
                    && !(first == 198 && second == 51 && third == 100)
                    && !(first == 203 && second == 0 && third == 113);
        }
        if (address instanceof Inet6Address) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            boolean globalUnicast = (first & 0xe0) == 0x20;
            boolean documentation = first == 0x20 && (second & 0xff) == 0x01
                    && (bytes[2] & 0xff) == 0x0d && (bytes[3] & 0xff) == 0xb8;
            boolean specialUse = first == 0x20 && (second & 0xff) == 0x01
                    && bytes[2] == 0 && (bytes[3] & 0xfe) == 0;
            boolean sixToFour = first == 0x20 && (second & 0xff) == 0x02;
            boolean documentation3fff = first == 0x3f && (second & 0xf0) == 0xf0;
            boolean discardOnly = first == 0x01 && second == 0x00
                    && Arrays.equals(Arrays.copyOfRange(bytes, 2, 8), new byte[6]);
            return globalUnicast && !documentation && !specialUse && !sixToFour
                    && !documentation3fff && !discardOnly;
        }
        return false;
    }

    private static final class PinnedSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String hostname;

        private PinnedSSLSocketFactory(SSLSocketFactory delegate, String hostname) {
            this.delegate = delegate;
            this.hostname = hostname;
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
        public Socket createSocket() throws IOException {
            return configure((SSLSocket) delegate.createSocket());
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return configure((SSLSocket) delegate.createSocket(socket, hostname, port, autoClose));
        }

        private SSLSocket configure(SSLSocket socket) {
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            if (!hostname.contains(":") && !hostname.matches("[0-9.]+")) {
                parameters.setServerNames(java.util.List.of(new SNIHostName(hostname)));
            }
            socket.setSSLParameters(parameters);
            return socket;
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return configure((SSLSocket) delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return configure((SSLSocket) delegate.createSocket(host, port, localAddress, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return configure((SSLSocket) delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return configure((SSLSocket) delegate.createSocket(address, port, localAddress, localPort));
        }
    }
    
}
