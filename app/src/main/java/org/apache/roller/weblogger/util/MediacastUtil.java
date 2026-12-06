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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;


/**
 * Utility for deailing with mediacast files.
 */
public final class MediacastUtil {
    
    private static final Log LOG = LogFactory.getLog(MediacastUtil.class);
    // TODO(developer): Replace "media.example.com" with the trusted media hosts for this deployment
    private static final Set<String> TRUSTED_HOSTS = Set.of("media.example.com");
    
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
            URI parsedUrl = new URI(url);
            String scheme = parsedUrl.getScheme();
            String host = parsedUrl.getHost();
            if (scheme == null || host == null || parsedUrl.isOpaque()
                    || parsedUrl.getRawUserInfo() != null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || !TRUSTED_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                throw new MalformedURLException("URL is not an approved HTTP(S) destination");
            }

            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new UnknownHostException(host);
            }
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) {
                    throw new MalformedURLException("URL resolves to a non-public address");
                }
            }

            int port = parsedUrl.getPort() == -1
                    ? ("https".equalsIgnoreCase(scheme) ? 443 : 80) : parsedUrl.getPort();
            InetAddress vettedAddress = addresses[0];
            String requestTarget = parsedUrl.getRawPath();
            if (requestTarget == null || requestTarget.isEmpty()) {
                requestTarget = "/";
            }
            if (parsedUrl.getRawQuery() != null) {
                requestTarget += "?" + parsedUrl.getRawQuery();
            }
            String hostHeader = host + (parsedUrl.getPort() == -1 ? "" : ":" + parsedUrl.getPort());
            int response;
            String message;
            String contentType = null;
            long length = -1;
            try (Socket socket = new Socket()) {
                socket.connect(new java.net.InetSocketAddress(vettedAddress, port), 5000);
                socket.setSoTimeout(5000);
                Socket requestSocket = socket;
                if ("https".equalsIgnoreCase(scheme)) {
                    SSLSocketFactory sslSocketFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                    SSLSocket sslSocket = (SSLSocket) sslSocketFactory.createSocket(socket, host, port, true);
                    javax.net.ssl.SSLParameters sslParameters = sslSocket.getSSLParameters();
                    sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
                    sslParameters.setServerNames(java.util.Collections.singletonList(new SNIHostName(host)));
                    sslSocket.setSSLParameters(sslParameters);
                    sslSocket.startHandshake();
                    requestSocket = sslSocket;
                }
                try (Socket connectedSocket = requestSocket;
                        BufferedOutputStream output = new BufferedOutputStream(connectedSocket.getOutputStream());
                        BufferedInputStream input = new BufferedInputStream(connectedSocket.getInputStream())) {
                    output.write(("HEAD " + requestTarget + " HTTP/1.1\r\nHost: " + hostHeader
                            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                    String statusLine = readHeaderLine(input);
                    String[] statusParts = statusLine.split(" ", 3);
                    if (statusParts.length < 2) {
                        throw new IOException("Invalid HTTP response status");
                    }
                    response = Integer.parseInt(statusParts[1]);
                    message = statusParts.length == 3 ? statusParts[2] : "";
                    int headerBytes = statusLine.length();
                    String header;
                    while ((header = readHeaderLine(input)) != null && !header.isEmpty()) {
                        headerBytes += header.length();
                        if (headerBytes > 65536) {
                            throw new IOException("HTTP response headers are too large");
                        }
                        int separator = header.indexOf(':');
                        if (separator > 0) {
                            String name = header.substring(0, separator).trim();
                            String value = header.substring(separator + 1).trim();
                            if ("Content-Type".equalsIgnoreCase(name)) {
                                contentType = value;
                            } else if ("Content-Length".equalsIgnoreCase(name)) {
                                length = Long.parseLong(value);
                            }
                        }
                    }
                }
            }
            
            if(response != 200) {
                LOG.debug("Mediacast error " + response + ":" + message + " from url " + url);
                throw new MediacastException(BAD_RESPONSE, "weblogEdit.mediaCastResponseError");
            } else {
                
                if(contentType == null || length == -1) {
                    LOG.debug("Response valid, but contentType or length is invalid");
                    throw new MediacastException(INCOMPLETE, "weblogEdit.mediaCastLacksContentTypeOrLength");
                }
                
                resource = new MediacastResource(url, contentType, length);
                LOG.debug("Valid mediacast resource = " + resource.toString());
                
            }
        } catch (MalformedURLException | URISyntaxException mfue) {
            LOG.debug("Malformed MediaCast url: " + url);
            throw new MediacastException(BAD_URL, "weblogEdit.mediaCastUrlMalformed", mfue);
        } catch (Exception e) {
            LOG.error("ERROR while checking MediaCast URL: " + url + ": " + e.getMessage());
            throw new MediacastException(CHECK_FAILED, "weblogEdit.mediaCastFailedFetchingInfo", e);
        }      
        return resource;
    }

    private static String readHeaderLine(BufferedInputStream input) throws IOException {
        StringBuilder line = new StringBuilder();
        int value;
        while ((value = input.read()) != -1 && value != '\n') {
            if (value != '\r') {
                line.append((char) value);
                if (line.length() > 8192) {
                    throw new IOException("HTTP response header line is too large");
                }
            }
        }
        return value == -1 && line.length() == 0 ? null : line.toString();
    }

    private static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first != 0 && first < 224
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 192 && second == 0)
                    && !(first == 192 && second == 88 && third == 99)
                    && !(first == 192 && second == 168)
                    && !(first == 198 && (second == 18 || second == 19 || second == 51))
                    && !(first == 203 && second == 0 && third == 113);
        }

        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        return (first & 0xe0) == 0x20
                && !(first == 0x20 && second == 0x01
                        && ((bytes[2] & 0xfe) == 0x00
                                || ((bytes[2] & 0xff) == 0x0d && (bytes[3] & 0xff) == 0xb8)))
                && !(first == 0x20 && second == 0x02)
                && !(first == 0x3f && second == 0xff);
    }
    
}
