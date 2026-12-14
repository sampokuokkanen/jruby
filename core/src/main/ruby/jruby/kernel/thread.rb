class Thread
  @ignore_deadlock = false

  class << self
    attr_accessor :ignore_deadlock
  end
end
class Thread::Backtrace::Location
  # Returns the Prism node executing in this frame (e.g. the CallNode which raised), as in Ruby 4.1, or nil
  # if unknown. Spans are only recorded for interpreted code built by the Prism parser (-Xparser.prism).
  #
  # The node selection follows TruffleRuby's Truffle::ProcOperations.syntax_tree.
  def syntax_tree
    location = __syntax_tree_location__
    return nil unless location
    span = location.__send__(:__source_span__)
    return nil unless span
    path = location.absolute_path
    return nil unless path
    lineno = location.lineno

    require 'prism'
    start_offset, length = span
    end_offset = start_offset + length

    # Several nodes can share the exact same span (e.g. a StatementsNode wrapping a single call, or the
    # SymbolNode and implicit CallNode of `target(missing:)`), so collect every candidate.
    candidates = []
    stack = [[Prism.parse_file(path).value, 0]]
    until stack.empty?
      node, depth = stack.pop
      next unless node.start_offset <= start_offset && node.end_offset >= end_offset

      candidates << [node, depth] if node.start_offset == start_offset && node.end_offset == end_offset
      node.compact_child_nodes.reverse_each { |child| stack << [child, depth + 1] }
    end

    eligible = candidates.reject do |node,|
      case node
      when Prism::ProgramNode, Prism::StatementsNode, Prism::BeginNode, Prism::EmbeddedStatementsNode,
          Prism::MatchWriteNode, Prism::ItParametersNode, Prism::NumberedParametersNode, Prism::AssocNode,
          Prism::AssocSplatNode, Prism::NoKeywordsParameterNode
        true
      else
        false
      end
    end
    eligible = candidates if eligible.empty?
    node = eligible.max_by(&:last)&.first

    # A span recorded by JIT'd code may be stale (e.g. from a callee); only trust it if it covers this frame's line
    node if node && node.start_line <= lineno && lineno <= node.end_line
  end
end
