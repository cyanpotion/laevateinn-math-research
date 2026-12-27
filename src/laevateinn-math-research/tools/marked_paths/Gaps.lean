import Weights

/- V3C48–50. Read a word as S^a₀ D S^a₁ D ... D S^aₖ.
   The empty word has one gap of size zero. -/
namespace Gaps
open D05 Coeff

/-- The accumulator counts single steps since the previous double step. -/
private def collect : Nat → Word → List Nat
  | i, [] => [i]
  | i, false :: w => collect (i+1) w
  | i, true :: w => i :: collect 0 w

def encode (w : Word) : List Nat := collect 0 w

def decode : List Nat → Word
  | [] => []
  | i :: gs => List.replicate i false ++ (if gs = [] then [] else true :: decode gs)

private theorem collect_stats (i : Nat) (w : Word) :
    (collect i w).length = w.count true + 1 ∧ (collect i w).sum = i + w.count false := by
  induction w generalizing i with
  | nil => simp [collect]
  | cons b w ih =>
    cases b <;> simp [collect, (ih _).1, (ih _).2] <;> omega

theorem encode_stats (w : Word) :
    (encode w).length = w.count true + 1 ∧ (encode w).sum = w.count false := by
  simpa [encode] using collect_stats 0 w

private theorem decode_collect (i : Nat) (w : Word) :
    decode (collect i w) = List.replicate i false ++ w := by
  induction w generalizing i with
  | nil => simp [collect, decode]
  | cons b w ih =>
    cases b with
    | true =>
      have ne : collect 0 w ≠ [] := by
        intro h
        have hl := (collect_stats 0 w).1
        simp [h] at hl
      simp [collect, decode, ne, ih]
    | false =>
      rw [collect, ih]
      induction i with
      | zero => rfl
      | succ i hi =>
        rw [List.replicate_succ, List.cons_append, hi, List.replicate_succ, List.cons_append]

theorem decode_encode (w : Word) : decode (encode w) = w := by
  simpa [encode] using decode_collect 0 w

private theorem collect_units (i m : Nat) (w : Word) :
    collect i (List.replicate m false ++ w) = collect (i+m) w := by
  induction m generalizing i with
  | zero => rfl
  | succ m ih =>
    rw [List.replicate_succ, List.cons_append, collect, ih, show i+1+m = i+(m+1) by omega]

theorem encode_decode (gs : List Nat) (h : gs ≠ []) : encode (decode gs) = gs := by
  induction gs with
  | nil => contradiction
  | cons m gs ih =>
    rw [encode, decode, collect_units, Nat.zero_add]
    by_cases ht : gs = []
    · subst gs
      simp [collect]
    · rw [ite_eq_right ht, collect]
      exact congrArg (List.cons m) (ih ht)

/-- Enumerate the ordered gap vectors, using the word order of D05.words. -/
def vectors (s k : Nat) : List (List Nat) := (words (s+k) k).map encode

theorem mem_vectors (gs : List Nat) (s k : Nat) :
    gs ∈ vectors s k ↔ gs.length = k + 1 ∧ gs.sum = s := by
  rw [vectors, List.mem_map]
  constructor
  · rintro ⟨w, hw, rfl⟩
    obtain ⟨hs, hk⟩ := (mem_fixed w s k).mp hw
    rw [(encode_stats w).1, (encode_stats w).2, hs, hk]
    exact ⟨rfl, rfl⟩
  · rintro ⟨hl, hs⟩
    have he := encode_decode gs (by intro h; simp [h] at hl)
    have hc := encode_stats (decode gs)
    rw [he] at hc
    exact ⟨decode gs, (mem_fixed _ s k).mpr (by omega), he⟩

theorem nodup_vectors (s k : Nat) : (vectors s k).Nodup := by
  have inj : Function.Injective encode := by
    intro u v h
    simpa [decode_encode] using congrArg decode h
  exact List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (inj e)) (nodup_words (s+k) k))

theorem length_vectors (s k : Nat) : (vectors s k).length = binom (s+k) k := by
  rw [vectors, List.length_map, length_words]

/-- Physical length n is s + 2k. The bound prevents truncation of s in Nat. -/
theorem physical_vectors (n k : Nat) (h : 2*k ≤ n) :
    (vectors (n-2*k) k).length = binom (n-k) k ∧
    (∀ gs, gs ∈ vectors (n-2*k) k ↔ gs.length = k+1 ∧ gs.sum + 2*k = n) := by
  constructor
  · rw [length_vectors, show n-2*k+k = n-k by omega]
  · intro gs
    rw [mem_vectors]
    omega

private theorem only_vector (s k : Nat) (v : List Nat) (h : ∀ gs ∈ vectors s k, gs = v) :
    vectors s k = [v] := by
  have hp : 0 < (vectors s k).length := by rw [length_vectors]; exact binom_pos s k
  have hn := nodup_vectors s k
  cases he : vectors s k with
  | nil => simp [he] at hp
  | cons g gs =>
    rw [he] at hn h
    have hg := h g (by simp)
    cases gs with
    | nil => rw [hg]
    | cons a rest =>
      have ha := h a (by simp)
      simp [hg, ha] at hn

theorem no_doubles (s : Nat) : vectors s 0 = [[s]] := by
  apply only_vector
  intro gs h
  obtain ⟨hl, hs⟩ := (mem_vectors gs s 0).mp h
  cases gs with
  | nil => contradiction
  | cons g gs =>
    simp at hl
    subst gs
    simp at hs
    rw [hs]

theorem no_singles (k : Nat) : vectors 0 k = [List.replicate (k+1) 0] := by
  apply only_vector
  intro gs h
  obtain ⟨hl, hs⟩ := (mem_vectors gs 0 k).mp h
  rw [← hl]
  clear hl h
  induction gs with
  | nil => rfl
  | cons g gs ih =>
    rw [List.sum_cons] at hs
    rw [List.length_cons, List.replicate_succ, show g = 0 by omega]
    exact congrArg (List.cons 0) (ih (by omega))

/-- At each gap, b is the next double step's color and r is the number
    of earlier red double steps. Only the next gap uses the updated state. -/
def score (b : Bool) (r : Nat) : List Nat → Nat
  | [] => 0
  | m :: ms => m * (1 + r) + score (!b) (if b then r + 1 else r) ms

/-- Includes zero-sized gaps, which contribute no entries to the list. -/
def blocks (b : Bool) (r : Nat) : List Nat → List Nat
  | [] => []
  | m :: ms => List.replicate m (1 + r) ++ blocks (!b) (if b then r + 1 else r) ms

private theorem marks_units (m : Nat) (w : Word) (b : Bool) (r : Nat) :
    marks r (paint b (List.replicate m false ++ w)) =
      List.replicate m (1+r) ++ marks r (paint b w) := by
  induction m with
  | zero => rfl
  | succ m ih => simp [List.replicate_succ, paint, marks, ih]

theorem marks_blocks (gs : List Nat) (b : Bool) (r : Nat) :
    marks r (paint b (decode gs)) = blocks b r gs := by
  induction gs generalizing b r with
  | nil => rfl
  | cons m gs ih =>
    rw [decode, marks_units, blocks]
    by_cases ht : gs = []
    · subst gs
      rfl
    · rw [ite_eq_right ht]
      cases b <;> simp [paint, marks, ih]

private theorem sum_copies (m a : Nat) : (List.replicate m a).sum = m * a := by
  induction m with
  | zero => simp
  | succ m ih => simp [List.replicate_succ, ih, Nat.succ_mul, Nat.add_comm]

theorem sum_marks (gs : List Nat) (b : Bool) (r : Nat) :
    (marks r (paint b (decode gs))).sum = score b r gs := by
  rw [marks_blocks]
  induction gs generalizing b r with
  | nil => rfl
  | cons m gs ih => rw [blocks, List.sum_append, sum_copies, ih, score]

/-- With no double step, only one coloring contributes. -/
def contribution (gs : List Nat) : Nat :=
  if gs.length = 1 then score true 0 gs else score true 0 gs + score false 0 gs

theorem weight_encode (w : Word) : contribution (encode w) = weight w := by
  rw [contribution, (encode_stats w).1, ← sum_marks, ← sum_marks, decode_encode, weight, colorings]
  by_cases hk : w.count true = 0 <;> simp [hk]

theorem sum_vectors (s k : Nat) : ((vectors s k).map contribution).sum = fixed s k := by
  simp [vectors, List.map_map, Function.comp_def, weight_encode, fixed]

end Gaps

#print axioms Gaps.encode_stats
#print axioms Gaps.decode_encode
#print axioms Gaps.encode_decode
#print axioms Gaps.mem_vectors
#print axioms Gaps.nodup_vectors
#print axioms Gaps.length_vectors
#print axioms Gaps.physical_vectors
#print axioms Gaps.no_doubles
#print axioms Gaps.no_singles
#print axioms Gaps.marks_blocks
#print axioms Gaps.sum_marks
#print axioms Gaps.weight_encode
#print axioms Gaps.sum_vectors
