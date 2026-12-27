#pragma once

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace haruka {

struct JsonValue {
  enum class Type { Null, Bool, Number, String, Array, Object };
  Type type = Type::Null;
  bool boolVal = false;
  double numVal = 0.0;
  std::string strVal;
  std::vector<JsonValue> arrVal;
  std::unordered_map<std::string, JsonValue> objVal;

  bool isObject() const { return type == Type::Object; }
  bool isArray() const { return type == Type::Array; }
  bool isString() const { return type == Type::String; }
  bool isNumber() const { return type == Type::Number; }

  const JsonValue* find(const std::string& key) const {
    if (type != Type::Object) return nullptr;
    auto it = objVal.find(key);
    return it == objVal.end() ? nullptr : &it->second;
  }

  const JsonValue& at(const std::string& key) const;
  int64_t asInt64() const { return static_cast<int64_t>(numVal); }
  int asInt() const { return static_cast<int>(numVal); }
  double asDouble() const { return numVal; }
  const std::string& asString() const { return strVal; }
};

bool parseJson(const char* data, size_t len, JsonValue& out, std::string& err);
bool parseJsonFile(const std::string& path, JsonValue& out, std::string& err);

} // namespace haruka
