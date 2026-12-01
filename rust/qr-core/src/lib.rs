use std::ffi::{CStr, CString};
use std::os::raw::c_char;

fn json_escape(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

fn payload_json(kind: &str, raw: &str, fields: &[(&str, String)]) -> String {
    let mut out = String::from("{\"type\":\"");
    out.push_str(kind);
    out.push_str("\",\"raw\":\"");
    out.push_str(&json_escape(raw));
    out.push_str("\",\"fields\":{");
    for (index, (key, value)) in fields.iter().enumerate() {
        if index > 0 {
            out.push(',');
        }
        out.push('"');
        out.push_str(&json_escape(key));
        out.push_str("\":\"");
        out.push_str(&json_escape(value));
        out.push('"');
    }
    out.push_str("}}");
    out
}

fn parse_wifi(raw: &str) -> Vec<(&'static str, String)> {
    let mut fields = Vec::new();
    let body = raw.strip_prefix("WIFI:").unwrap_or(raw);
    for part in body.split(';') {
        if let Some((key, value)) = part.split_once(':') {
            match key {
                "S" => fields.push(("ssid", value.to_string())),
                "P" => fields.push(("password", value.to_string())),
                "T" => fields.push(("security", value.to_string())),
                "H" => fields.push(("hidden", value.to_string())),
                _ => {}
            }
        }
    }
    fields
}

fn parse_vcard(raw: &str) -> Vec<(&'static str, String)> {
    let mut fields = Vec::new();
    for line in raw.lines() {
        if let Some((key, value)) = line.split_once(':') {
            match key.trim() {
                "FN" => fields.push(("name", value.trim().to_string())),
                "TEL" => fields.push(("phone", value.trim().to_string())),
                "EMAIL" => fields.push(("email", value.trim().to_string())),
                "ORG" => fields.push(("organization", value.trim().to_string())),
                "URL" => fields.push(("url", value.trim().to_string())),
                _ => {}
            }
        }
    }
    fields
}

fn parse_tlv(bytes: &[u8]) -> Vec<(String, String)> {
    let mut items = Vec::new();
    let mut index = 0usize;
    while index + 4 <= bytes.len() {
        let Ok(tag) = std::str::from_utf8(&bytes[index..index + 2]) else {
            break;
        };
        let Ok(length) = std::str::from_utf8(&bytes[index + 2..index + 4])
            .unwrap_or("")
            .parse::<usize>()
        else {
            break;
        };
        let start = index + 4;
        let Some(end) = start.checked_add(length) else {
            break;
        };
        if end > bytes.len() {
            break;
        }
        let Ok(value) = std::str::from_utf8(&bytes[start..end]) else {
            break;
        };
        items.push((tag.to_string(), value.to_string()));
        index = end;
    }
    items
}

fn bank_name(bin: &str) -> String {
    let name = match bin {
        "970403" => "Sacombank",
        "970405" => "Agribank",
        "970407" => "Techcombank",
        "970409" => "Bac A Bank",
        "970412" => "PVcomBank",
        "970414" => "OceanBank",
        "970415" => "VietinBank",
        "970416" => "ACB",
        "970418" => "BIDV",
        "970419" => "NCB",
        "970420" => "VRB",
        "970421" => "VRB",
        "970422" => "MB Bank",
        "970423" => "TPBank",
        "970424" => "Shinhan Bank",
        "970425" => "ABBank",
        "970426" => "MSB",
        "970427" => "VietABank",
        "970428" => "Nam A Bank",
        "970429" => "SCB",
        "970430" => "PGBank",
        "970431" => "Eximbank",
        "970432" => "VPBank",
        "970433" => "VietBank",
        "970434" => "IndovinaBank",
        "970436" => "Vietcombank",
        "970437" => "HDBank",
        "970438" => "BaoVietBank",
        "970439" => "PVcomBank",
        "970440" => "SeABank",
        "970441" => "VIB",
        "970442" => "Hong Leong Bank",
        "970443" => "SHB",
        "970444" => "CB Bank",
        "970446" => "COOPBANK",
        "970448" => "OCB",
        "970449" => "LPBank",
        "970452" => "KienLongBank",
        "970454" => "VietCapitalBank",
        "970455" => "IBK",
        "970456" => "IBK",
        "970457" => "Woori Bank",
        "970458" => "UOB",
        "970459" => "CIMB",
        "970460" => "VietBank",
        "970461" => "VietABank",
        "970462" => "VietBank",
        _ => return format!("BIN {bin}"),
    };
    name.to_string()
}

fn parse_emvco(raw: &str) -> Option<Vec<(&'static str, String)>> {
    if !raw.starts_with("000201") {
        return None;
    }
    let items = parse_tlv(raw.as_bytes());
    if items.is_empty() {
        return None;
    }

    let mut provider: Option<String> = None;
    let mut bank: Option<String> = None;
    let mut account: Option<String> = None;
    let mut name: Option<String> = None;
    let mut amount: Option<String> = None;
    let mut currency: Option<String> = None;
    let mut content: Option<String> = None;
    let mut bill: Option<String> = None;
    let mut country: Option<String> = None;
    let mut category: Option<String> = None;
    let mut city: Option<String> = None;

    for (tag, value) in &items {
        let tag_number: u8 = tag.parse().unwrap_or(0);
        if (26..=51).contains(&tag_number) {
            let sub_items = parse_tlv(value.as_bytes());
            let guid = sub_items
                .iter()
                .find(|(sub_tag, _)| sub_tag == "00")
                .map(|(_, sub_value)| sub_value.clone())
                .unwrap_or_default();
            if guid == "A000000727" {
                provider = Some("VietQR".to_string());
                if let Some((_, account_info)) = sub_items.iter().find(|(sub_tag, _)| sub_tag == "01") {
                    if account_info.len() > 6 {
                        bank = Some(bank_name(&account_info[..6]));
                        account = Some(account_info[6..].to_string());
                    }
                }
            } else if guid.to_ascii_lowercase().contains("zalopay") {
                provider = Some("ZaloPay".to_string());
            } else if !guid.is_empty() {
                provider = Some(guid);
            }
            continue;
        }
        match tag.as_str() {
            "52" => category = Some(value.clone()),
            "53" => {
                currency = Some(if value == "704" {
                    "VND".to_string()
                } else {
                    value.clone()
                })
            }
            "54" => amount = Some(value.clone()),
            "58" => country = Some(value.clone()),
            "59" => name = Some(value.clone()),
            "60" => city = Some(value.clone()),
            "62" => {
                for (sub_tag, sub_value) in parse_tlv(value.as_bytes()) {
                    match sub_tag.as_str() {
                        "01" => bill = Some(sub_value),
                        "08" => content = Some(sub_value),
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }

    let mut fields = Vec::new();
    if let Some(value) = provider {
        fields.push(("provider", value));
    }
    if let Some(value) = bank {
        fields.push(("bank", value));
    }
    if let Some(value) = account {
        fields.push(("account", value));
    }
    if let Some(value) = name {
        fields.push(("name", value));
    }
    if let Some(value) = amount {
        fields.push(("amount", value));
    }
    if let Some(value) = currency {
        fields.push(("currency", value));
    }
    if let Some(value) = content {
        fields.push(("content", value));
    }
    if let Some(value) = bill {
        fields.push(("bill", value));
    }
    if let Some(value) = country {
        fields.push(("country", value));
    }
    if let Some(value) = category {
        fields.push(("category", value));
    }
    if let Some(value) = city {
        fields.push(("city", value));
    }
    Some(fields)
}

pub fn parse_payload(raw: &str) -> String {
    let value = raw.trim();
    let lower = value.to_ascii_lowercase();

    if lower.starts_with("http://") || lower.starts_with("https://") {
        return payload_json("url", raw, &[("url", value.to_string())]);
    }
    if lower.starts_with("wifi:") {
        let fields = parse_wifi(value);
        return payload_json("wifi", raw, &fields);
    }
    if lower.starts_with("begin:vcard") {
        let fields = parse_vcard(value);
        return payload_json("vcard", raw, &fields);
    }
    if lower.starts_with("geo:") {
        return payload_json("geo", raw, &[("coordinates", value[4..].to_string())]);
    }
    if lower.starts_with("tel:") {
        return payload_json("tel", raw, &[("number", value[4..].to_string())]);
    }
    if lower.starts_with("sms:") || lower.starts_with("smsto:") {
        return payload_json("sms", raw, &[]);
    }
    if lower.starts_with("mailto:") {
        return payload_json("email", raw, &[("address", value[7..].to_string())]);
    }
    if let Some(fields) = parse_emvco(value) {
        return payload_json("payment", raw, &fields);
    }
    payload_json("text", raw, &[])
}

/// Parses a scanned QR payload and returns a JSON string.
/// The caller must release the returned string with `qr_free_string`.
///
/// # Safety
/// `input` must be a valid null-terminated UTF-8 C string.
#[no_mangle]
pub unsafe extern "C" fn qr_parse_payload(input: *const c_char) -> *mut c_char {
    if input.is_null() {
        return std::ptr::null_mut();
    }
    let raw = match CStr::from_ptr(input).to_str() {
        Ok(text) => text,
        Err(_) => return std::ptr::null_mut(),
    };
    match CString::new(parse_payload(raw)) {
        Ok(text) => text.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Releases a string returned by `qr_parse_payload`.
///
/// # Safety
/// `value` must come from `qr_parse_payload` and must not be used after this call.
#[no_mangle]
pub unsafe extern "C" fn qr_free_string(value: *mut c_char) {
    if !value.is_null() {
        drop(CString::from_raw(value));
    }
}

#[cfg(test)]
mod tests {
    use super::parse_payload;

    #[test]
    fn parses_url() {
        let json = parse_payload("https://example.com");
        assert!(json.contains("\"type\":\"url\""));
        assert!(json.contains("https://example.com"));
    }

    #[test]
    fn parses_wifi() {
        let json = parse_payload("WIFI:T:WPA;S:HomeNet;P:secret123;;");
        assert!(json.contains("\"type\":\"wifi\""));
        assert!(json.contains("HomeNet"));
    }

    #[test]
    fn parses_payment() {
        let json = parse_payload("000201010211530370454061000005802VN5913EXAMPLE STORE6005HANOI6304ABCD");
        assert!(json.contains("\"type\":\"payment\""));
        assert!(json.contains("EXAMPLE STORE"));
    }

    #[test]
    fn parses_vietqr() {
        let json = parse_payload("00020101021238450010A00000072701159704361234567890208QRIBFTTA530370454061000005802VN5912NGUYEN VAN A62080804TEST6304ABCD");
        assert!(json.contains("\"provider\":\"VietQR\""));
        assert!(json.contains("\"bank\":\"Vietcombank\""));
        assert!(json.contains("\"account\":\"123456789\""));
        assert!(json.contains("\"amount\":\"100000\""));
        assert!(json.contains("\"content\":\"TEST\""));
    }

    #[test]
    fn falls_back_to_text() {
        let json = parse_payload("hello");
        assert!(json.contains("\"type\":\"text\""));
    }
}
