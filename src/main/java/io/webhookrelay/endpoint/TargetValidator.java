package io.webhookrelay.endpoint;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;

/**
 * Stops endpoints from pointing at internal addresses (SSRF). It runs when an endpoint is created and
 * again right before every delivery, so a hostname that later resolves to a private address is refused.
 */
public class TargetValidator {

    private final boolean allowPrivate;

    public TargetValidator(boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
    }

    public void validate(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new InvalidTargetException("The URL is not valid.");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new InvalidTargetException("The URL must start with http:// or https://.");
        }
        if (uri.getHost() == null) {
            throw new InvalidTargetException("The URL must include a host.");
        }
        if (uri.getUserInfo() != null) {
            throw new InvalidTargetException("The URL must not contain credentials.");
        }
        if (allowPrivate) {
            return;
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            throw new InvalidTargetException("The host does not resolve.");
        }
        for (InetAddress address : addresses) {
            if (isInternal(address)) {
                throw new InvalidTargetException("The URL points to a private or internal address.");
            }
        }
    }

    static boolean isInternal(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet6Address) {
            return (b[0] & 0xfe) == 0xfc; // fc00::/7 unique local
        }
        return b[0] == 100 && (b[1] & 0xc0) == 0x40; // 100.64.0.0/10 carrier-grade NAT
    }
}
