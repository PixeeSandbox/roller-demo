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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.IDN;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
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

    private static final String ALLOWED_HOSTS_PROPERTY = "roller.mediacast.allowedHosts";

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
            URL destination = new URL(url);
            URI uri = destination.toURI();
            InetAddress[] addresses = validateDestination(destination, uri);
            HeadResponse responseData = requestHead(destination, uri, addresses[0]);
            int response = responseData.statusCode;
            String message = responseData.statusMessage;

            if(response != 200) {
                LOG.debug("Mediacast error " + response + ":" + message + " from url " + url);
                throw new MediacastException(BAD_RESPONSE, "weblogEdit.mediaCastResponseError");
            } else {
                String contentType = responseData.contentType;
                long length = responseData.contentLength;
                
                if(contentType == null || length == -1) {
                    LOG.debug("Response valid, but contentType or length is invalid");
                    throw new MediacastException(INCOMPLETE, "weblogEdit.mediaCastLacksContentTypeOrLength");
                }
                
                resource = new MediacastResource(url, contentType, length);
                LOG.debug("Valid mediacast resource = " + resource.toString());
                
            }
        } catch (MediacastException e) {
            throw e;
        } catch (MalformedURLException | java.net.URISyntaxException mfue) {
            LOG.debug("Malformed MediaCast url: " + url);
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", mfue);
        } catch (Exception e) {
            LOG.error("ERROR while checking MediaCast URL: " + url + ": " + e.getMessage());
            throw new MediacastException(CHECK_FAILED, "weblogEdit.mediaCastFailedFetchingInfo", e);
        }      
        return resource;
    }

    private static InetAddress[] validateDestination(URL destination, URI uri) throws MediacastException {
        String protocol = destination.getProtocol().toLowerCase(Locale.ROOT);
        String host = destination.getHost();
        int port = destination.getPort();
        if ((!"http".equals(protocol) && !"https".equals(protocol))
                || host == null || host.isBlank() || uri.getRawUserInfo() != null
                || port == 0 || port > 65535) {
            throw badUrl();
        }

        String normalizedHost;
        Set<String> allowedHosts = new HashSet<>();
        try {
            normalizedHost = normalizeHost(host);
            // TODO(developer): Replace the unset roller.mediacast.allowedHosts value with deployment-approved exact hostnames.
            Arrays.stream(System.getProperty(ALLOWED_HOSTS_PROPERTY, "").split(","))
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .map(MediacastUtil::normalizeHost)
                    .forEach(allowedHosts::add);
        } catch (IllegalArgumentException e) {
            throw badUrl();
        }
        if (!allowedHosts.contains(normalizedHost)) {
            throw badUrl();
        }

        try {
            InetAddress[] addresses = InetAddress.getAllByName(normalizedHost);
            if (addresses.length == 0) {
                throw badUrl();
            }
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    throw badUrl();
                }
            }
            return addresses;
        } catch (IOException e) {
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", e);
        }
    }

    private static String normalizeHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if (normalized.indexOf(':') < 0) {
            normalized = IDN.toASCII(normalized, IDN.USE_STD3_ASCII_RULES);
            if (normalized.endsWith(".")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
        }
        return normalized;
    }

    private static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first != 0 && first < 224
                    && !(first == 10)
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 127)
                    && !(first == 169 && second == 254)
                    && !(first == 172 && second >= 16 && second <= 31)
                    && !(first == 192 && (second == 0 || second == 168))
                    && !(first == 192 && second == 88 && third == 99)
                    && !(first == 198 && (second == 18 || second == 19))
                    && !(first == 198 && second == 51 && third == 100)
                    && !(first == 203 && second == 0 && third == 113);
        }

        return (bytes[0] & 0xff) >= 0x20 && (bytes[0] & 0xff) <= 0x3f
                && !(bytes[0] == 0x20 && (bytes[1] & 0xff) == 0x01
                    && (bytes[2] & 0xfe) == 0)
                && !(bytes[0] == 0x20 && (bytes[1] & 0xff) == 0x01
                    && (bytes[2] & 0xff) == 0x0d && (bytes[3] & 0xff) == 0xb8);
    }

    private static HeadResponse requestHead(URL destination, URI uri, InetAddress address) throws IOException {
        String protocol = destination.getProtocol().toLowerCase(Locale.ROOT);
        String host = normalizeHost(destination.getHost());
        int port = destination.getPort() == -1 ? destination.getDefaultPort() : destination.getPort();
        String requestTarget = uri.getRawPath();
        if (requestTarget == null || requestTarget.isEmpty()) {
            requestTarget = "/";
        }
        if (uri.getRawQuery() != null) {
            requestTarget += "?" + uri.getRawQuery();
        }
        String hostHeader = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
        if (destination.getPort() != -1) {
            hostHeader += ":" + port;
        }

        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(address, port), 10000);
        socket.setSoTimeout(10000);
        if ("https".equals(protocol)) {
            SSLSocket sslSocket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(socket, host, port, true);
            SSLParameters parameters = sslSocket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            if (host.indexOf(':') < 0 && !host.matches("[0-9]+(\\.[0-9]+){3}")) {
                parameters.setServerNames(Arrays.asList(new SNIHostName(host)));
            }
            sslSocket.setSSLParameters(parameters);
            sslSocket.startHandshake();
            socket = sslSocket;
        }

        try (Socket connection = socket) {
            OutputStream output = connection.getOutputStream();
            String request = "HEAD " + requestTarget + " HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + "Connection: close\r\n\r\n";
            output.write(request.getBytes(StandardCharsets.ISO_8859_1));
            output.flush();

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.ISO_8859_1));
            String statusLine = reader.readLine();
            if (statusLine == null) {
                throw new IOException("Empty response from mediacast URL");
            }
            String[] statusParts = statusLine.split(" ", 3);
            if (statusParts.length < 2) {
                throw new IOException("Malformed response from mediacast URL");
            }
            int statusCode = Integer.parseInt(statusParts[1]);
            String statusMessage = statusParts.length == 3 ? statusParts[2] : "";
            String contentType = null;
            long contentLength = -1;
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                int separator = header.indexOf(':');
                if (separator > 0) {
                    String name = header.substring(0, separator).trim();
                    String value = header.substring(separator + 1).trim();
                    if ("Content-Type".equalsIgnoreCase(name)) {
                        contentType = value;
                    } else if ("Content-Length".equalsIgnoreCase(name)) {
                        try {
                            contentLength = Long.parseLong(value);
                        } catch (NumberFormatException e) {
                            contentLength = -1;
                        }
                    }
                }
            }
            return new HeadResponse(statusCode, statusMessage, contentType, contentLength);
        }
    }

    private static MediacastException badUrl() {
        return new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed");
    }

    private static final class HeadResponse {
        private final int statusCode;
        private final String statusMessage;
        private final String contentType;
        private final long contentLength;

        private HeadResponse(int statusCode, String statusMessage, String contentType, long contentLength) {
            this.statusCode = statusCode;
            this.statusMessage = statusMessage;
            this.contentType = contentType;
            this.contentLength = contentLength;
        }
    }

}
