#include "json_min.h"

#include <cctype>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>
#include <stdexcept>

namespace haruka {

const JsonValue& JsonValue::at(const std::string& key) const {
  auto* v = find(key);
  if (!v) throw std::runtime_error("JSON missing key: " + key);
  return *v;
}

namespace {

struct Parser {
  const char* p;
  const char* end;
  std::string err;

  void skipWs() {
    while (p < end && (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n')) ++p;
  }

  bool fail(const std::string& msg) {
    err = msg;
    return false;
  }

  static void appendUtf8(std::string& out, uint32_t cp) {
    if (cp <= 0x7Fu) {
      out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FFu) {
      out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
      out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0xFFFFu) {
      out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
      out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
      out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
      out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
      out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
      out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
      out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    }
  }

  bool parseHex4(uint32_t& val) {
    if (end - p < 4) return fail("truncated unicode escape");
    val = 0;
    for (int i = 0; i < 4; i++) {
      char c = *p++;
      val <<= 4;
      if (c >= '0' && c <= '9') val |= (c - '0');
      else if (c >= 'a' && c <= 'f') val |= (c - 'a' + 10);
      else if (c >= 'A' && c <= 'F') val |= (c - 'A' + 10);
      else return fail("invalid hex digit in unicode escape");
    }
    return true;
  }

  bool parseString(std::string& out) {
    if (p >= end || *p != '"') return fail("expected '\"'");
    ++p;
    out.clear();
    while (p < end) {
      char c = *p++;
      if (c == '"') return true;
      if (c == '\\') {
        if (p >= end) return fail("truncated escape");
        char e = *p++;
        switch (e) {
          case '"': out.push_back('"'); break;
          case '\\': out.push_back('\\'); break;
          case '/': out.push_back('/'); break;
          case 'b': out.push_back('\b'); break;
          case 'f': out.push_back('\f'); break;
          case 'n': out.push_back('\n'); break;
          case 'r': out.push_back('\r'); break;
          case 't': out.push_back('\t'); break;
          case 'u': {
            uint32_t cp = 0;
            if (!parseHex4(cp)) return false;
            if (cp >= 0xD800u && cp <= 0xDBFFu && end - p >= 2 && p[0] == '\\' && p[1] == 'u') {
              p += 2;
              uint32_t lo = 0;
              if (!parseHex4(lo)) return false;
              if (lo >= 0xDC00u && lo <= 0xDFFFu) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (lo - 0xDC00u));
              }
            }
            appendUtf8(out, cp);
            break;
          }
          default: return fail("invalid escape sequence");
        }
      } else {
        out.push_back(c);
      }
    }
    return fail("unterminated string");
  }

  bool parseNumber(double& out) {
    const char* start = p;
    if (p < end && *p == '-') ++p;
    if (p >= end) return fail("invalid number");
    if (*p == '0') ++p;
    else if (*p >= '1' && *p <= '9') {
      while (p < end && *p >= '0' && *p <= '9') ++p;
    } else return fail("invalid number");
    if (p < end && *p == '.') {
      ++p;
      if (p >= end || *p < '0' || *p > '9') return fail("invalid fraction");
      while (p < end && *p >= '0' && *p <= '9') ++p;
    }
    if (p < end && (*p == 'e' || *p == 'E')) {
      ++p;
      if (p < end && (*p == '+' || *p == '-')) ++p;
      if (p >= end || *p < '0' || *p > '9') return fail("invalid exponent");
      while (p < end && *p >= '0' && *p <= '9') ++p;
    }
    std::string tmp(start, p - start);
    char* ep = nullptr;
    out = std::strtod(tmp.c_str(), &ep);
    return ep == tmp.c_str() + tmp.size() ? true : fail("number conversion failed");
  }

  bool parseValue(JsonValue& out, int depth = 0) {
    if (depth > 64) return fail("JSON nesting too deep");
    skipWs();
    if (p >= end) return fail("unexpected EOF");
    char c = *p;
    if (c == 'n') {
      if (end - p < 4 || std::memcmp(p, "null", 4) != 0) return fail("invalid literal");
      p += 4;
      out.type = JsonValue::Type::Null;
      return true;
    }
    if (c == 't') {
      if (end - p < 4 || std::memcmp(p, "true", 4) != 0) return fail("invalid literal");
      p += 4;
      out.type = JsonValue::Type::Bool;
      out.boolVal = true;
      return true;
    }
    if (c == 'f') {
      if (end - p < 5 || std::memcmp(p, "false", 5) != 0) return fail("invalid literal");
      p += 5;
      out.type = JsonValue::Type::Bool;
      out.boolVal = false;
      return true;
    }
    if (c == '"') {
      out.type = JsonValue::Type::String;
      return parseString(out.strVal);
    }
    if (c == '[') {
      ++p;
      out.type = JsonValue::Type::Array;
      out.arrVal.clear();
      skipWs();
      if (p < end && *p == ']') { ++p; return true; }
      for (;;) {
        JsonValue elem;
        if (!parseValue(elem, depth + 1)) return false;
        out.arrVal.push_back(std::move(elem));
        skipWs();
        if (p >= end) return fail("unterminated array");
        if (*p == ']') { ++p; return true; }
        if (*p != ',') return fail("expected ',' or ']'");
        ++p;
      }
    }
    if (c == '{') {
      ++p;
      out.type = JsonValue::Type::Object;
      out.objVal.clear();
      skipWs();
      if (p < end && *p == '}') { ++p; return true; }
      for (;;) {
        skipWs();
        std::string key;
        if (!parseString(key)) return false;
        skipWs();
        if (p >= end || *p != ':') return fail("expected ':'");
        ++p;
        JsonValue val;
        if (!parseValue(val, depth + 1)) return false;
        out.objVal.emplace(std::move(key), std::move(val));
        skipWs();
        if (p >= end) return fail("unterminated object");
        if (*p == '}') { ++p; return true; }
        if (*p != ',') return fail("expected ',' or '}'");
        ++p;
      }
    }
    if (c == '-' || (c >= '0' && c <= '9')) {
      out.type = JsonValue::Type::Number;
      return parseNumber(out.numVal);
    }
    return fail(std::string("unexpected char: ") + c);
  }
};

} // namespace

bool parseJson(const char* data, size_t len, JsonValue& out, std::string& err) {
  Parser parser{data, data + len, {}};
  if (!parser.parseValue(out)) {
    err = parser.err;
    return false;
  }
  return true;
}

bool parseJsonFile(const std::string& path, JsonValue& out, std::string& err) {
  std::ifstream ifs(path, std::ios::binary);
  if (!ifs) {
    err = "cannot open file: " + path;
    return false;
  }
  std::ostringstream oss;
  oss << ifs.rdbuf();
  std::string content = oss.str();
  return parseJson(content.data(), content.size(), out, err);
}

} // namespace haruka
