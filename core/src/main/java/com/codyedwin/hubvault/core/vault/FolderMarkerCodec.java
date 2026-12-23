package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.LayoutException;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import org.json.JSONException;
import org.json.JSONObject;

/** Strict JSON codec for {@link VaultFolder} markers. */
public final class FolderMarkerCodec {
    public static final int MAX_MARKER_BYTES = 64 * 1024;
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "format", "id", "name", "parentId", "createdAt"));

    private FolderMarkerCodec() {}

    public static String encode(VaultFolder folder) {
        if (folder == null) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "Folder is required");
        }
        try {
            JSONObject o = new JSONObject();
            o.put("format", folder.format());
            o.put("id", folder.id().toString());
            o.put("name", folder.name());
            o.put("parentId", folder.parentId() == null ? JSONObject.NULL
                    : folder.parentId().toString());
            o.put("createdAt", folder.createdAt());
            return o.toString();
        } catch (JSONException e) {
            throw new VaultException(VaultException.Code.IO, "Failed to encode folder marker", e);
        }
    }

    public static byte[] encodeUtf8(VaultFolder folder) {
        return encode(folder).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    public static VaultFolder decode(byte[] utf8) {
        if (utf8 == null || utf8.length == 0) {
            throw new VaultException(VaultException.Code.INTEGRITY, "Folder marker is empty");
        }
        if (utf8.length > MAX_MARKER_BYTES) {
            throw new VaultException(VaultException.Code.INTEGRITY, "Folder marker is too large");
        }
        return decode(new String(utf8, java.nio.charset.StandardCharsets.UTF_8));
    }

    public static VaultFolder decode(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new VaultException(VaultException.Code.INTEGRITY, "Folder marker is empty");
        }
        try {
            JSONObject o = new JSONObject(json);
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String key = it.next();
                if (!KEYS.contains(key)) {
                    throw new VaultException(VaultException.Code.INTEGRITY,
                            "Folder marker has unknown field: " + key);
                }
            }
            for (String key : KEYS) {
                if (!o.has(key)) {
                    throw new VaultException(VaultException.Code.INTEGRITY,
                            "Folder marker is missing field: " + key);
                }
            }
            String format = requireString(o, "format");
            FileId id;
            try {
                id = FileId.parse(requireString(o, "id"));
            } catch (LayoutException e) {
                throw new VaultException(VaultException.Code.INTEGRITY,
                        "Folder marker has invalid id", e);
            }
            String name = requireString(o, "name");
            Object rawParent = o.opt("parentId");
            FileId parentId = null;
            if (rawParent != null && rawParent != JSONObject.NULL) {
                if (!(rawParent instanceof String)) {
                    throw new VaultException(VaultException.Code.INTEGRITY,
                            "Folder marker parentId must be a string or null");
                }
                try {
                    parentId = FileId.parse((String) rawParent);
                } catch (LayoutException e) {
                    throw new VaultException(VaultException.Code.INTEGRITY,
                            "Folder marker has invalid parentId", e);
                }
            }
            String createdAt = requireString(o, "createdAt");
            try {
                return new VaultFolder(format, id, name, parentId, createdAt);
            } catch (VaultException e) {
                if (e.code() == VaultException.Code.INTEGRITY) {
                    throw e;
                }
                throw new VaultException(VaultException.Code.INTEGRITY,
                        "Folder marker is invalid: " + e.getMessage(), e);
            }
        } catch (JSONException e) {
            throw new VaultException(VaultException.Code.INTEGRITY,
                    "Folder marker is not valid JSON", e);
        }
    }

    private static String requireString(JSONObject o, String key) {
        Object v = o.opt(key);
        if (!(v instanceof String)) {
            throw new VaultException(VaultException.Code.INTEGRITY,
                    "Folder marker field " + key + " must be a string");
        }
        return (String) v;
    }
}
